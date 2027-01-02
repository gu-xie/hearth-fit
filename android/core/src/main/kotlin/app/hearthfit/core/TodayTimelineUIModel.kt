package app.hearthfit.core

import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * Pure, platform-agnostic UI presentation logic for the Today Timeline + Three-Ring Scorecard (#91).
 * 1:1 parity with iOS's `TodayTimelineUIModel.swift`.
 */

data class TodayHeaderCollapseState(
    val isCollapsed: Boolean = false,
) {
    fun updated(scrollDeltaFromNow: Double): TodayHeaderCollapseState =
        copy(isCollapsed = nextCollapsedState(isCollapsed, scrollDeltaFromNow))

    companion object {
        /** Scroll distance (logical px / dp / pt) away from the Now anchor that collapses the hero. */
        const val COLLAPSE_THRESHOLD: Double = 42.0

        /** Hysteresis restore threshold to prevent oscillation around 42. */
        const val EXPAND_THRESHOLD: Double = 18.0

        /** Distance away from Now before showing the floating "Now ↑ / Now ↓" chip. */
        const val FLOATING_NOW_THRESHOLD: Double = 110.0

        /** Motion duration in milliseconds (< 200 ms budget). */
        const val TRANSITION_DURATION_MS: Int = 170

        fun nextCollapsedState(
            currentlyCollapsed: Boolean,
            scrollDeltaFromNow: Double,
        ): Boolean {
            if (!scrollDeltaFromNow.isFinite()) return currentlyCollapsed
            val distance = abs(scrollDeltaFromNow)
            if (!currentlyCollapsed && distance >= COLLAPSE_THRESHOLD) return true
            if (currentlyCollapsed && distance < EXPAND_THRESHOLD) return false
            return currentlyCollapsed
        }

        fun floatingReturnLabel(scrollDeltaFromNow: Double): String? {
            if (!scrollDeltaFromNow.isFinite() || abs(scrollDeltaFromNow) <= FLOATING_NOW_THRESHOLD) {
                return null
            }
            return if (scrollDeltaFromNow < 0) "Now ↓" else "Now ↑"
        }
    }
}

enum class TodayHeroLayoutMode {
    SplitTwoColumn,
    StackedRingsAboveVerdict,
}

data class TodayResponsiveLayout(
    val isDualPane: Boolean,
    val heroMode: TodayHeroLayoutMode,
    val showLatestPastPeek: Boolean,
) {
    companion object {
        const val NARROW_HERO_BREAKPOINT: Double = 368.0
        const val DUO_UNFOLDED_BREAKPOINT: Double = 720.0
        const val PAST_PEEK_MIN_WIDTH: Double = 375.0

        fun resolve(
            viewportWidth: Double,
            isLargeAccessibilityText: Boolean,
            hasPastItems: Boolean,
        ): TodayResponsiveLayout {
            val dualPane = viewportWidth >= DUO_UNFOLDED_BREAKPOINT && !isLargeAccessibilityText
            val heroMode = if (dualPane || viewportWidth <= NARROW_HERO_BREAKPOINT || isLargeAccessibilityText) {
                TodayHeroLayoutMode.StackedRingsAboveVerdict
            } else {
                TodayHeroLayoutMode.SplitTwoColumn
            }
            val showPeek = hasPastItems &&
                !dualPane &&
                !isLargeAccessibilityText &&
                viewportWidth >= PAST_PEEK_MIN_WIDTH
            return TodayResponsiveLayout(
                isDualPane = dualPane,
                heroMode = heroMode,
                showLatestPastPeek = showPeek,
            )
        }
    }
}

enum class TodayRingKind(val title: String) {
    Recovery("Recovery"),
    Strain("Strain"),
    Sleep("Sleep"),
}

enum class TodayRingVisualTone {
    High,
    Moderate,
    Low,
    Accent,
    Sleep,
    Unavailable,
}

data class TodayRingDisplayModel(
    val kind: TodayRingKind,
    val title: String,
    val centerValue: String,
    val subtitle: String,
    val progress: Double,
    val isDashed: Boolean,
    val tone: TodayRingVisualTone,
    val latestReadingLabel: String,
    val accessibilityLabel: String,
    val accessibilityHint: String,
)

data class TodayPastFeedSegment(
    val id: String,
    val label: String,
    val fraction: Double,
    val tone: Tone,
) {
    enum class Tone {
        SleepDeep, SleepCore, SleepRem, SleepAwake,
        Zone1, Zone2, Zone3, Zone4, Zone5,
    }
}

data class TodayLatestReadingDetail(
    val kind: TodayRingKind,
    val title: String,
    val readingTimestampLabel: String,
    val summary: String,
    val isCachedOrHistorical: Boolean,
    val needsPermission: Boolean,
    val recoveryScore: Int? = null,
    val recoveryUsualLow: Int? = null,
    val recoveryUsualHigh: Int? = null,
    val recoveryUsualMedian: Int? = null,
    val recoveryBandGlyph: String? = null,
    val recoveryBandTitle: String? = null,
    val rows: List<Row> = emptyList(),
    val strainTotalFormatted: String? = null,
    val sleepStageSegments: List<TodayPastFeedSegment> = emptyList(),
    val footerNote: String = "",
) {
    data class Row(
        val id: String,
        val badge: String?,
        val label: String,
        val value: String,
    )
}

sealed interface TodayMergeStatus {
    data object None : TodayMergeStatus
    data class Merged(val summary: String) : TodayMergeStatus
    data class PendingDuplicate(val summary: String) : TodayMergeStatus
}

data class TodayPastFeedCardModel(
    val id: String,
    val kind: Kind,
    val timestampLabel: String,
    val sourceLabel: String,
    val title: String,
    val metricSummary: String,
    /** Exact strain points rounded to 0.1 so sum(pastFeedItems.strainPoints) == strainRingTotal strictly. */
    val strainPoints: Double,
    val takeaway: String? = null,
    val segments: List<TodayPastFeedSegment> = emptyList(),
    val hourlyBars: List<Double> = emptyList(),
    val mergeStatus: TodayMergeStatus = TodayMergeStatus.None,
    val detailTarget: TodayRingKind = TodayRingKind.Strain,
    val workoutId: String? = null,
    val walk: TodayWalkSummary? = null,
) {
    enum class Kind {
        Sleep,
        CardioWorkout,
        LightActivity,
        StrengthSession,
        ActivityBlock,
        Steps;

        companion object {
            fun forWorkout(activity: WeekActivity?): Kind = when {
                activity == WeekActivity.Cardio -> CardioWorkout
                activity?.isStrength == true -> StrengthSession
                else -> LightActivity
            }
        }
    }

    val displayTitle get() = when {
        walk != null -> "◌ ${walk.title}"
        kind == Kind.LightActivity -> "$title · Light activity"
        else -> title
    }

    val formattedStrainChip: String?
        get() = if (walk == null && strainPoints > 0.0) "+${TodayStrainFormatter.format(strainPoints)} strain" else null

    /** Completed sessions counted by the "↑ N completed today" pill (sleep + finished workouts, excluding steps). */
    val countsAsCompletedSession: Boolean
        get() = when (kind) {
            Kind.Sleep, Kind.CardioWorkout, Kind.LightActivity, Kind.StrengthSession -> true
            Kind.ActivityBlock, Kind.Steps -> false
        }
}

object TodayStrainFormatter {
    fun roundTenth(value: Double): Double {
        if (!value.isFinite() || value <= 0.0) return 0.0
        return round(value * 10.0) / 10.0
    }

    fun format(value: Double): String {
        val rounded = roundTenth(value)
        val whole = round(rounded)
        return if (abs(rounded - whole) < 0.0001) {
            whole.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }
}

data class TodayHistoricalRecovery(
    val score: Int,
    val dateLabel: String,
)

data class TodayHistoricalSleep(
    val asleepMinutes: Int,
    val dateLabel: String,
    val source: String,
)

data class TodayTimelinePresentation(
    val pastFeedItems: List<TodayPastFeedCardModel>,
    /** Exact sum of pastFeedItems.sumOf { it.strainPoints }, rounded to 0.1. */
    val strainRingTotal: Double?,
    val strainTarget: Double?,
    val recoveryRing: TodayRingDisplayModel,
    val strainRing: TodayRingDisplayModel,
    val sleepRing: TodayRingDisplayModel,
    val completedSessionCount: Int,
    val latestPastPeekTitle: String?,
    val recoveryDetail: TodayLatestReadingDetail,
    val strainDetail: TodayLatestReadingDetail,
    val sleepDetail: TodayLatestReadingDetail,
) {
    val dayKind = WeekClassifier.classify(
        lifting = pastFeedItems.any { it.kind == TodayPastFeedCardModel.Kind.StrengthSession },
        aerobic = pastFeedItems.any { it.kind == TodayPastFeedCardModel.Kind.CardioWorkout },
    )

    val isRecordedRest = dayKind == WeekDayKind.Rest && pastFeedItems.any {
        it.kind == TodayPastFeedCardModel.Kind.Steps || it.kind == TodayPastFeedCardModel.Kind.LightActivity
    }

    fun detail(ring: TodayRingKind): TodayLatestReadingDetail = when (ring) {
        TodayRingKind.Recovery -> recoveryDetail
        TodayRingKind.Strain -> strainDetail
        TodayRingKind.Sleep -> sleepDetail
    }

    fun detail(card: TodayPastFeedCardModel): TodayLatestReadingDetail {
        if (card.kind == TodayPastFeedCardModel.Kind.Sleep) return sleepDetail
        return TodayLatestReadingDetail(
            kind = TodayRingKind.Strain,
            title = card.title,
            readingTimestampLabel = card.timestampLabel + " · " + card.sourceLabel,
            summary = listOfNotNull(card.metricSummary, card.takeaway).joinToString(" · "),
            isCachedOrHistorical = false, needsPermission = false,
            rows = card.segments.map { TodayLatestReadingDetail.Row(it.id, null, it.label, "${round(it.fraction * 100).toInt()}%") },
            sleepStageSegments = card.segments, footerNote = card.formattedStrainChip.orEmpty(),
        )
    }

    val completedJumpPillLabel: String?
        get() = if (completedSessionCount > 0) "↑ $completedSessionCount completed today" else null

    val formattedStrainSum: String
        get() = strainRingTotal?.let(TodayStrainFormatter::format) ?: "—"
}

const val MISSING_LAST_NIGHT = "No sleep recorded last night"

object TodayTimelinePresentationBuilder {
    private val defaultTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun build(
        snapshot: TodayTimelineSnapshot,
        zone: ZoneId = ZoneId.systemDefault(),
        recoveryUsualLow: Int? = null,
        recoveryUsualHigh: Int? = null,
        recoveryUsualMedian: Int? = null,
        historicalRecovery: TodayHistoricalRecovery? = null,
        historicalSleep: TodayHistoricalSleep? = null,
        baselineNights: Int? = null,
        needsHealthPermission: Boolean = false,
        isOffline: Boolean = false,
        sleepGoalMinutes: Int = TodayScorecardConfig.defaultSleepGoalMinutes,
        hrvSummary: String? = null,
        rhrSummary: String? = null,
        sleepStages: List<TodayPastFeedSegment> = emptyList(),
        dayWorkouts: List<HealthWorkout> = emptyList(),
        includeOvernightSummary: Boolean = false,
        timeFormatter: (Instant) -> String = { instant ->
            instant.atZone(zone).format(defaultTimeFormatter)
        },
    ): TodayTimelinePresentation {
        val cards = mutableListOf<TodayPastFeedCardModel>()

        if (includeOvernightSummary && historicalSleep != null && historicalSleep.asleepMinutes > 0 &&
            snapshot.pastItems.none { it.kind == TodayTimelineItem.Kind.sleep }
        ) {
            val minutes = historicalSleep.asleepMinutes
            val percent = round(minutes * 100.0 / sleepGoalMinutes.coerceAtLeast(1)).toInt()
            cards += TodayPastFeedCardModel(
                id = "sleep:overnight", kind = TodayPastFeedCardModel.Kind.Sleep,
                timestampLabel = historicalSleep.dateLabel, sourceLabel = historicalSleep.source,
                title = "Sleep · ${formatSleepSpaced(minutes)}", metricSummary = "$percent% of ${formatGoalShort(sleepGoalMinutes)}",
                strainPoints = 0.0, segments = sleepStages, detailTarget = TodayRingKind.Sleep,
            )
        }
        for (item in snapshot.pastItems) {
            val workout = dayWorkouts.firstOrNull { it.id == item.importedWorkoutId }
            val roundedStrain = TodayStrainFormatter.roundTenth(item.strainContribution)
            val kind: TodayPastFeedCardModel.Kind
            val target: TodayRingKind
            val segments: List<TodayPastFeedSegment>
            val mergeStatus: TodayMergeStatus

            when (item.kind) {
                TodayTimelineItem.Kind.sleep -> {
                    kind = TodayPastFeedCardModel.Kind.Sleep
                    target = TodayRingKind.Sleep
                    segments = sleepStages
                    mergeStatus = TodayMergeStatus.None
                }
                TodayTimelineItem.Kind.importedWorkout -> {
                    kind = TodayPastFeedCardModel.Kind.forWorkout(item.activity)
                    target = TodayRingKind.Strain
                    segments = workout?.heartRateZones.orEmpty().filter { it.fraction > 0 }.map {
                        TodayPastFeedSegment(it.zone.shortLabel, it.zone.shortLabel, it.fraction,
                            TodayPastFeedSegment.Tone.entries[TodayPastFeedSegment.Tone.Zone1.ordinal + it.zone.ordinal])
                    }
                    mergeStatus = TodayMergeStatus.None
                }
                TodayTimelineItem.Kind.hearthFitSession -> {
                    kind = TodayPastFeedCardModel.Kind.StrengthSession
                    target = TodayRingKind.Strain
                    segments = emptyList()
                    mergeStatus = if (item.importedWorkoutId != null) {
                        TodayMergeStatus.Merged("Merged watch + Hearth Fit · 1 tap to review")
                    } else {
                        TodayMergeStatus.None
                    }
                }
                TodayTimelineItem.Kind.activityBlock -> {
                    kind = TodayPastFeedCardModel.Kind.ActivityBlock
                    target = TodayRingKind.Strain
                    segments = emptyList()
                    mergeStatus = TodayMergeStatus.None
                }
            }

            val anchor = if (item.kind == TodayTimelineItem.Kind.sleep) (item.endTime ?: item.time) else item.time
            val timeStr = timeFormatter(anchor)
            val sourceStr = if (item.kind == TodayTimelineItem.Kind.sleep) "Last night" else item.sourceName

            cards.add(
                TodayPastFeedCardModel(
                    id = item.id,
                    kind = kind,
                    timestampLabel = timeStr,
                    sourceLabel = sourceStr,
                    walk = item.walk,
                    title = if (item.kind == TodayTimelineItem.Kind.sleep) "Sleep · ${item.keyMetric}" else item.title,
                    metricSummary = item.keyMetric,
                    strainPoints = roundedStrain,
                    takeaway = workout?.averageHeartRate?.let { "Average heart rate · ${round(it).toInt()} bpm" },
                    segments = segments,
                    mergeStatus = mergeStatus,
                    detailTarget = target,
                    workoutId = (item.importedWorkoutId ?: item.sessionId)?.toString(),
                ),
            )
        }

        val steps = snapshot.stepsToday
        if (steps != null && steps > 0) {
            val stepsStrain = TodayStrainFormatter.roundTenth(steps / 1000.0)
            val formattedSteps = NumberFormat.getIntegerInstance(Locale.US).format(steps)
            cards.add(
                TodayPastFeedCardModel(
                    id = "steps:today",
                    kind = TodayPastFeedCardModel.Kind.Steps,
                    timestampLabel = if (includeOvernightSummary) "Day total" else timeFormatter(snapshot.now),
                    sourceLabel = "Activity",
                    title = "$formattedSteps steps",
                    metricSummary = "Day total",
                    strainPoints = stepsStrain,
                    takeaway = "Daily steps count toward strain.",

                    detailTarget = TodayRingKind.Strain,
                ),
            )
        }

        return assemblePresentation(
            cards = cards,
            hasStepsSignal = snapshot.stepsToday != null,
            recoveryState = snapshot.scorecard.recovery,
            sleepState = snapshot.scorecard.sleep,
            strainTarget = snapshot.scorecard.strainTarget,
            recoveryUsualLow = recoveryUsualLow,
            recoveryUsualHigh = recoveryUsualHigh,
            recoveryUsualMedian = recoveryUsualMedian,
            historicalRecovery = historicalRecovery,
            historicalSleep = historicalSleep,
            baselineNights = baselineNights,
            needsHealthPermission = needsHealthPermission,
            isOffline = isOffline,
            sleepGoalMinutes = sleepGoalMinutes,
            nowTimeLabel = timeFormatter(snapshot.now),
            hrvSummary = hrvSummary,
            rhrSummary = rhrSummary,
            sleepStages = sleepStages,
        )
    }

    fun assemblePresentation(
        cards: List<TodayPastFeedCardModel>,
        hasStepsSignal: Boolean,
        canonical: Boolean = false,
        canonicalStrain: Double? = null,
        historicalStrain: Pair<Double, String>? = null,
        wakeTime: String? = null,
        recoveryState: TodayRingState,
        sleepState: TodayRingState,
        strainTarget: Double?,
        recoveryUsualLow: Int? = null,
        recoveryUsualHigh: Int? = null,
        recoveryUsualMedian: Int? = null,
        historicalRecovery: TodayHistoricalRecovery? = null,
        historicalSleep: TodayHistoricalSleep? = null,
        missingLastNight: Boolean = false,
        baselineNights: Int? = null,
        needsHealthPermission: Boolean = false,
        isOffline: Boolean = false,
        sleepGoalMinutes: Int = TodayScorecardConfig.defaultSleepGoalMinutes,
        nowTimeLabel: String = "Today",
        hrvSummary: String? = null,
        rhrSummary: String? = null,
        sleepStages: List<TodayPastFeedSegment> = emptyList(),
    ): TodayTimelinePresentation {
        // 1. Exact strain sum invariant: strainRingTotal == sum(pastFeedItems.strainPoints).
        val hasStrainActivity = cards.any { it.strainPoints > 0.0 } || hasStepsSignal
        val rawCardSum = cards.sumOf { TodayStrainFormatter.roundTenth(it.strainPoints) }
        val strainRingTotal = if (canonical) canonicalStrain?.let(TodayStrainFormatter::roundTenth) else if (hasStrainActivity) TodayStrainFormatter.roundTenth(rawCardSum) else null

        fun emptyNightRing(kind: TodayRingKind) = TodayRingDisplayModel(
            kind = kind, title = kind.title, centerValue = "–", subtitle = MISSING_LAST_NIGHT,
            progress = 0.0, isDashed = true, tone = TodayRingVisualTone.Unavailable,
            latestReadingLabel = MISSING_LAST_NIGHT, accessibilityLabel = "${kind.title} ring: $MISSING_LAST_NIGHT.",
            accessibilityHint = "Double tap for details.",
        )
        val overnight = (wakeTime?.let { "Last night · $it" } ?: "Last night") + if (isOffline) " · Cached" else ""
        val previousLoad = historicalStrain.takeIf { strainRingTotal == null }
        val resolvedRecoveryScore: Int?
        val recoveryReadingLabel: String
        val recoveryIsHistorical: Boolean
        when (recoveryState) {
            is TodayRingState.Available -> {
                resolvedRecoveryScore = round(recoveryState.value).toInt()
                recoveryReadingLabel = overnight
                recoveryIsHistorical = isOffline
            }
            is TodayRingState.Missing -> {
                if (historicalRecovery != null && !missingLastNight && !needsHealthPermission) {
                    resolvedRecoveryScore = historicalRecovery.score
                    recoveryReadingLabel = historicalRecovery.dateLabel
                    recoveryIsHistorical = true
                } else {
                    resolvedRecoveryScore = null
                    recoveryReadingLabel = recoveryState.cause
                    recoveryIsHistorical = false
                }
            }
        }

        val recoveryBandGlyph: String?
        val recoveryBandTitle: String?
        val recoveryRing: TodayRingDisplayModel
        if (resolvedRecoveryScore != null) {
            val (glyph, bandTitle, tone) = when {
                resolvedRecoveryScore >= 75 -> Triple("▲", "High", TodayRingVisualTone.High)
                resolvedRecoveryScore >= 55 -> Triple("◆", "Moderate", TodayRingVisualTone.Moderate)
                else -> Triple("▼", "Low", TodayRingVisualTone.Low)
            }
            recoveryBandGlyph = glyph
            recoveryBandTitle = bandTitle
            val sub = if (recoveryIsHistorical) recoveryReadingLabel else "$glyph $bandTitle"
            recoveryRing = TodayRingDisplayModel(
                kind = TodayRingKind.Recovery,
                title = "Recovery",
                centerValue = resolvedRecoveryScore.toString(),
                subtitle = sub,
                progress = (resolvedRecoveryScore / 100.0).coerceIn(0.0, 1.0),
                isDashed = false,
                tone = tone,
                latestReadingLabel = recoveryReadingLabel,
                accessibilityLabel = "Recovery ring: $resolvedRecoveryScore out of 100, $bandTitle, $recoveryReadingLabel.",
                accessibilityHint = "Double tap for breakdown and usual range.",
            )
        } else if (missingLastNight) {
            recoveryBandGlyph = null
            recoveryBandTitle = null
            recoveryRing = emptyNightRing(TodayRingKind.Recovery)
        } else if (needsHealthPermission) {
            recoveryBandGlyph = "○"
            recoveryBandTitle = "No access"
            recoveryRing = TodayRingDisplayModel(
                kind = TodayRingKind.Recovery,
                title = "Recovery",
                centerValue = if (canonical) "–" else "—",
                subtitle = "Connect Health",
                progress = 0.0,
                isDashed = true,
                tone = TodayRingVisualTone.Unavailable,
                latestReadingLabel = "Health permission needed",
                accessibilityLabel = "Recovery ring: unavailable, Health permission needed.",
                accessibilityHint = "Double tap to connect Health.",
            )
        } else {
            val nights = (baselineNights ?: 0).coerceIn(0, 7)
            val sub = if (nights < 7) "Day ${nights.coerceAtLeast(1)} of 7" else (recoveryState.missingCause ?: "Building")
            recoveryBandGlyph = "○"
            recoveryBandTitle = "Building"
            val readingLbl = if (nights < 7) {
                "Building baseline · Day ${nights.coerceAtLeast(1)} of 7"
            } else {
                recoveryState.missingCause ?: "No reading yet"
            }
            recoveryRing = TodayRingDisplayModel(
                kind = TodayRingKind.Recovery,
                title = "Recovery",
                centerValue = if (canonical) "–" else "—",
                subtitle = sub,
                progress = 0.0,
                isDashed = true,
                tone = TodayRingVisualTone.Unavailable,
                latestReadingLabel = readingLbl,
                accessibilityLabel = "Recovery ring: unavailable, $sub.",
                accessibilityHint = "Double tap for baseline progress.",
            )
        }

        // 3. Strain ring + exact itemized breakdown matching pastFeedItems.
        val effectiveTarget = if (resolvedRecoveryScore != null || (strainTarget ?: 0.0) > 0.0) strainTarget else null
        val strainRing = if (strainRingTotal != null) {
            val formattedTotal = TodayStrainFormatter.format(strainRingTotal)
            if (effectiveTarget != null && effectiveTarget > 0.0 && resolvedRecoveryScore != null) {
                val formattedTarget = TodayStrainFormatter.format(effectiveTarget)
                val sub = if (isOffline) "$formattedTotal / $formattedTarget local" else "$formattedTotal / $formattedTarget target"
                TodayRingDisplayModel(
                    kind = TodayRingKind.Strain,
                    title = "Strain",
                    centerValue = formattedTotal,
                    subtitle = sub,
                    progress = (strainRingTotal / effectiveTarget).coerceIn(0.0, 1.0),
                    isDashed = false,
                    tone = TodayRingVisualTone.Accent,
                    latestReadingLabel = if (isOffline) "Today · On-device log" else "Today through $nowTimeLabel",
                    accessibilityLabel = "Strain ring: $formattedTotal of $formattedTarget target.",
                    accessibilityHint = "Double tap for activity breakdown.",
                )
            } else {
                TodayRingDisplayModel(
                    kind = TodayRingKind.Strain,
                    title = "Strain",
                    centerValue = formattedTotal,
                    subtitle = "$formattedTotal · raw load",
                    progress = (strainRingTotal / (effectiveTarget ?: 60.0).coerceAtLeast(1.0)).coerceIn(0.0, 1.0),
                    isDashed = false,
                    tone = TodayRingVisualTone.Accent,
                    latestReadingLabel = "Today through $nowTimeLabel",
                    accessibilityLabel = "Strain ring: $formattedTotal raw load.",
                    accessibilityHint = "Double tap for activity breakdown.",
                )
            }
        } else {
            TodayRingDisplayModel(
                kind = TodayRingKind.Strain,
                title = "Strain",
                centerValue = if (canonical) "–" else "—",
                subtitle = "No activity yet",
                progress = 0.0,
                isDashed = true,
                tone = TodayRingVisualTone.Unavailable,
                latestReadingLabel = "Today through $nowTimeLabel",
                accessibilityLabel = "Strain ring: unavailable, no activity recorded yet today.",
                accessibilityHint = "Double tap for activity breakdown.",
            )
        }

        // 4. Sleep ring + latest completed reading detail.
        val resolvedSleepMinutes: Int?
        val sleepReadingLabel: String
        val sleepSourceNote: String
        val sleepIsHistorical: Boolean
        when (sleepState) {
            is TodayRingState.Available -> {
                resolvedSleepMinutes = round(sleepState.value).toInt()
                sleepReadingLabel = overnight
                sleepSourceNote = cards.firstOrNull { it.kind == TodayPastFeedCardModel.Kind.Sleep }?.sourceLabel ?: "Overnight sleep"
                sleepIsHistorical = isOffline
            }
            is TodayRingState.Missing -> {
                if (historicalSleep != null && !missingLastNight && !needsHealthPermission) {
                    resolvedSleepMinutes = historicalSleep.asleepMinutes
                    sleepReadingLabel = historicalSleep.dateLabel
                    sleepSourceNote = historicalSleep.source
                    sleepIsHistorical = true
                } else {
                    resolvedSleepMinutes = null
                    sleepReadingLabel = if (needsHealthPermission) "Health permission needed" else sleepState.cause
                    sleepSourceNote = "No sleep source connected yet"
                    sleepIsHistorical = false
                }
            }
        }

        val goalShort = formatGoalShort(sleepGoalMinutes)
        val sleepRing = if (resolvedSleepMinutes != null && resolvedSleepMinutes > 0) {
            val compact = formatSleepCompact(resolvedSleepMinutes)
            val full = formatSleepSpaced(resolvedSleepMinutes)
            val sub = if (sleepIsHistorical) sleepReadingLabel else "$full / $goalShort"
            TodayRingDisplayModel(
                kind = TodayRingKind.Sleep,
                title = "Sleep",
                centerValue = compact,
                subtitle = sub,
                progress = (resolvedSleepMinutes.toDouble() / sleepGoalMinutes.coerceAtLeast(1)).coerceIn(0.0, 1.0),
                isDashed = false,
                tone = TodayRingVisualTone.Sleep,
                latestReadingLabel = sleepReadingLabel,
                accessibilityLabel = "Sleep ring: $full of $goalShort goal, $sleepReadingLabel.",
                accessibilityHint = "Double tap for sleep stages.",
            )
        } else if (missingLastNight) {
            emptyNightRing(TodayRingKind.Sleep)
        } else if (needsHealthPermission) {
            TodayRingDisplayModel(
                kind = TodayRingKind.Sleep,
                title = "Sleep",
                centerValue = if (canonical) "–" else "—",
                subtitle = "Connect Health",
                progress = 0.0,
                isDashed = true,
                tone = TodayRingVisualTone.Unavailable,
                latestReadingLabel = "Health permission needed",
                accessibilityLabel = "Sleep ring: unavailable, Health permission needed.",
                accessibilityHint = "Double tap to connect Health.",
            )
        } else {
            TodayRingDisplayModel(
                kind = TodayRingKind.Sleep,
                title = "Sleep",
                centerValue = if (canonical) "–" else "—",
                subtitle = "No reading",
                progress = 0.0,
                isDashed = true,
                tone = TodayRingVisualTone.Unavailable,
                latestReadingLabel = sleepReadingLabel,
                accessibilityLabel = "Sleep ring: unavailable, $sleepReadingLabel.",
                accessibilityHint = "Double tap for sleep details.",
            )
        }

        // 5. Latest completed reading detail sheets.
        val recoverySummary = when {
            resolvedRecoveryScore != null && recoveryUsualLow != null && recoveryUsualHigh != null -> {
                val relation = when {
                    resolvedRecoveryScore > recoveryUsualHigh -> "above"
                    resolvedRecoveryScore < recoveryUsualLow -> "below"
                    else -> "within"
                }
                "Score $resolvedRecoveryScore sits $relation your usual range ($recoveryUsualLow–$recoveryUsualHigh)."
            }
            resolvedRecoveryScore != null -> "Training estimate from overnight HRV, resting heart rate, and sleep."
            missingLastNight -> MISSING_LAST_NIGHT
            needsHealthPermission -> "Allow read access to HRV, Resting HR, and Sleep to calculate Recovery."
            else -> "Recovery needs 7 overnight readings before showing a score. Never guessed or zeroed."
        }
        val sleepPctText = resolvedSleepMinutes?.let { mins ->
            val pct = round(mins.toDouble() / sleepGoalMinutes.coerceAtLeast(1) * 100.0).toInt()
            "${formatSleepSpaced(mins)} · $pct% of $goalShort goal"
        }
        val recoveryDetail = TodayLatestReadingDetail(
            kind = TodayRingKind.Recovery,
            title = "Recovery · ${recoveryRing.centerValue}",
            readingTimestampLabel = recoveryRing.latestReadingLabel,
            summary = recoverySummary,
            isCachedOrHistorical = recoveryIsHistorical,
            needsPermission = needsHealthPermission,
            recoveryScore = resolvedRecoveryScore,
            recoveryUsualLow = recoveryUsualLow,
            recoveryUsualHigh = recoveryUsualHigh,
            recoveryUsualMedian = recoveryUsualMedian,
            recoveryBandGlyph = recoveryBandGlyph,
            recoveryBandTitle = recoveryBandTitle,
            rows = listOf(
                TodayLatestReadingDetail.Row(
                    id = "hrv",
                    badge = "40%",
                    label = "Overnight HRV",
                    value = hrvSummary ?: if (needsHealthPermission) "Permission required" else "Collecting baseline",
                ),
                TodayLatestReadingDetail.Row(
                    id = "rhr",
                    badge = "30%",
                    label = "Resting HR",
                    value = rhrSummary ?: if (needsHealthPermission) "Permission required" else "Collecting baseline",
                ),
                TodayLatestReadingDetail.Row(
                    id = "sleep",
                    badge = "30%",
                    label = "Sleep duration",
                    value = sleepPctText ?: if (needsHealthPermission) "Permission required" else "No reading",
                ),
            ),
            footerNote = "Training estimate only — compares overnight HRV, resting HR, and sleep against your 28-day median.",
        )

        val strainRows = cards
            .filter { it.strainPoints > 0.0 }
            .map { card ->
                TodayLatestReadingDetail.Row(
                    id = card.id,
                    badge = null,
                    label = card.title,
                    value = "+${TodayStrainFormatter.format(card.strainPoints)}",
                )
            }
        val formattedStrainTotal = (strainRingTotal ?: previousLoad?.first)?.let(TodayStrainFormatter::format) ?: "—"
        val strainDetailTitle = if (effectiveTarget != null && effectiveTarget > 0.0 && resolvedRecoveryScore != null && strainRingTotal != null) {
            "Strain · $formattedStrainTotal / ${TodayStrainFormatter.format(effectiveTarget)}"
        } else {
            "Strain · $formattedStrainTotal"
        }
        val strainDetail = TodayLatestReadingDetail(
            kind = TodayRingKind.Strain,
            title = strainDetailTitle,
            readingTimestampLabel = previousLoad?.second ?: strainRing.latestReadingLabel,
            summary = if (previousLoad != null) "Latest recorded daily load." else if (strainRingTotal != null) {
                "Additive daily load from today’s completed activities and steps."
            } else {
                "No completed workouts or steps recorded yet today."
            },
            isCachedOrHistorical = previousLoad != null || isOffline,
            needsPermission = false,
            rows = strainRows,
            strainTotalFormatted = formattedStrainTotal,
            footerNote = "Active minutes × effort ÷ 5, plus steps ÷ 1,000.",
        )

        val sleepRows = sleepStages.map { seg ->
            TodayLatestReadingDetail.Row(
                id = seg.id,
                badge = null,
                label = seg.label,
                value = "${round(seg.fraction * 100.0).toInt()}%",
            )
        }
        val sleepDetail = TodayLatestReadingDetail(
            kind = TodayRingKind.Sleep,
            title = "Sleep · ${resolvedSleepMinutes?.let(::formatSleepSpaced) ?: sleepRing.centerValue}",
            readingTimestampLabel = sleepRing.latestReadingLabel,
            summary = resolvedSleepMinutes?.let { mins ->
                val pct = round(mins.toDouble() / sleepGoalMinutes.coerceAtLeast(1) * 100.0).toInt()
                "${formatSleepSpaced(mins)} recorded ($pct% of your $goalShort sleep goal)."
            } ?: if (missingLastNight) MISSING_LAST_NIGHT else if (needsHealthPermission) {
                "Grant Sleep read access to see nightly sleep stages and bedtime targets."
            } else {
                "No overnight sleep recorded yet."
            },
            isCachedOrHistorical = sleepIsHistorical,
            needsPermission = needsHealthPermission && resolvedSleepMinutes == null,
            rows = sleepRows,
            sleepStageSegments = sleepStages,
            footerNote = if (missingLastNight) "" else sleepSourceNote,
        )

        val completedSessionCount = cards.count { it.countsAsCompletedSession }
        val latestPeekCard = cards.lastOrNull {
            it.countsAsCompletedSession && it.kind != TodayPastFeedCardModel.Kind.Sleep
        } ?: cards.lastOrNull { it.countsAsCompletedSession } ?: cards.lastOrNull()
        val latestPastPeekTitle = latestPeekCard?.let { card ->
            card.walk?.title ?: card.formattedStrainChip?.let { chip -> "${card.title} · $chip" } ?: card.title
        }

        return TodayTimelinePresentation(
            pastFeedItems = cards,
            strainRingTotal = strainRingTotal,
            strainTarget = effectiveTarget,
            recoveryRing = recoveryRing,
            strainRing = strainRing,
            sleepRing = sleepRing,
            completedSessionCount = completedSessionCount,
            latestPastPeekTitle = latestPastPeekTitle,
            recoveryDetail = recoveryDetail,
            strainDetail = strainDetail,
            sleepDetail = sleepDetail,
        )
    }

    fun formatSleepCompact(minutes: Int): String {
        val clamped = minutes.coerceAtLeast(0)
        val h = clamped / 60
        val m = clamped % 60
        if (h == 0) return "${m}m"
        return String.format(Locale.US, "%dh%02d", h, m)
    }

    fun formatSleepSpaced(minutes: Int): String {
        val clamped = minutes.coerceAtLeast(0)
        val h = clamped / 60
        val m = clamped % 60
        if (h == 0) return "${m}m"
        return if (m == 0) "${h}h" else "${h}h ${m}m"
    }

    fun formatGoalShort(minutes: Int): String {
        val hours = minutes.coerceAtLeast(60) / 60.0
        val whole = round(hours)
        return if (abs(hours - whole) < 0.01) {
            "${whole.toInt()}h"
        } else {
            String.format(Locale.US, "%.1fh", hours)
        }
    }
}

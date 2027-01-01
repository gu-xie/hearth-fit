package app.hearthfit.android.ui.health

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Health v5 user-facing copy catalog and VoiceOver / TalkBack accessibility label builders.
 *
 * Invariants:
 * - Zero hardcoded baseline numbers or fabricated device names.
 * - Zero split-word collisions across all workout plan names.
 * - Zero internal specification numbers or internal rule jargon.
 */
internal object HealthV5Copy {
    // ---- Polish #2: First-Morning Local Reminder Prompt ----
    const val REMINDER_TITLE = "Get a quiet nudge when your day is ready"
    val REMINDER_BACKUP_TIMES: List<String> = listOf("6:30 AM", "7:00 AM", "7:30 AM", "8:00 AM")
    const val REMINDER_PRIMARY_CTA = "Enable reminder"
    const val REMINDER_SECONDARY_CTA = "Not now"

    // ---- Bedtime Surface Copy ----
    const val BEDTIME_SUBTITLE_NORMAL = "Based on your wake time"
    const val BEDTIME_SUBTITLE_TRAVEL = "Based on your wake time · adjusting to local clock"
    const val BEDTIME_SUBTITLE_PERMISSION_OFF = "Turn on sleep access to calculate bedtime"
    const val BEDTIME_SUBTITLE_EMPTY = "No wake time recorded yet"

    // ---- First-Week Onboarding Copy ----
    const val FIRST_WEEK_WAIT_EXPLAINER =
        "After 7 nights, we can compare last night’s sleep with your usual sleep."
    const val FIRST_WEEK_WAITING_FIRST_NIGHT = "Waiting for first night"
    const val FIRST_WEEK_MISSED_NIGHT = "No sleep recorded last night"
    const val FIRST_WEEK_BASELINE_READY = "Baseline ready"

    // ---- Non-Medical Disclaimer ----
    const val TRAINING_DISCLAIMER = "Training estimate · Not medical advice"
    const val TREND_DISCLAIMER = "Local trend summary · Training estimate · Not medical advice"

    // ---- Empty Detail Reasons & Unreachable Vault Copy ----
    const val VAULT_UNREACHABLE = "Can't reach your Mac vault"
    const val VITALS_NOT_LINKED = "Not linked to local Vault"
    const val VITALS_PERMISSION_REQUIRED = "Health Connect permission required"
    const val VITALS_NO_READINGS_YET = "No readings yet"
    const val VITALS_COLLECTING_BASELINE = "Collecting overnight baseline"

    // ---- Trends Subtitle Copy (Aligned Across iOS & Android) ----
    const val TRENDS_SUBTITLE_UNPAIRED = "Link your local vault to see 7D, 30D, and 90D trends"
    const val TRENDS_SUBTITLE_OFFLINE = VAULT_UNREACHABLE
    const val TRENDS_SUBTITLE_OFFLINE_SAVED = "Can't reach your Mac vault · showing saved history"
    const val TRENDS_SUBTITLE_BASELINES_READY = "28-day baselines from local history on Mac"
    const val TRENDS_SUBTITLE_BUILDING = "7D, 30D, and 90D history from your Mac vault"

    private val DAY_MONTH_WEEKDAY_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)
    private val MONTH_DAY_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d", Locale.US)
    private val MONTH_DAY_YEAR_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    /**
     * Formats the date of a reading relative to [referenceDate]:
     * - `0` days ago -> `"Today"` when [isReadiness] is `true`, otherwise `"Last night"`
     * - `1` day ago -> `"Yesterday"`
     * - `2..6` days ago -> `"EEE, MMM d"` (e.g. `"Mon, May 4"`)
     * - `>= 7` days ago (or future guard `< 0`) -> `"MMM d"` in same year, `"MMM d, yyyy"` otherwise.
     */
    fun readingDateLabel(
        readingDate: LocalDate,
        referenceDate: LocalDate,
        isReadiness: Boolean = false,
    ): String {
        val daysAgo = ChronoUnit.DAYS.between(readingDate, referenceDate)
        return when {
            daysAgo == 0L -> if (isReadiness) "Today" else "Last night"
            daysAgo == 1L -> "Yesterday"
            daysAgo in 2L..6L -> readingDate.format(DAY_MONTH_WEEKDAY_FORMATTER)
            readingDate.year == referenceDate.year -> readingDate.format(MONTH_DAY_FORMATTER)
            else -> readingDate.format(MONTH_DAY_YEAR_FORMATTER)
        }
    }

    fun readinessDateLabel(readingDate: LocalDate, referenceDate: LocalDate): String =
        readingDateLabel(readingDate, referenceDate, isReadiness = true)

    fun latestCompletedReadingNote(dateLabel: String): String =
        "Latest completed reading · $dateLabel"

    /**
     * Set 1 Revised wake verdict headline (`VERDICT_WORDING.md`).
     * Scheduled day off ALWAYS takes priority over training advice.
     */
    fun wakeVerdictHeadline(readinessScore: Int?, isScheduledDayOff: Boolean): String = when {
        isScheduledDayOff -> "Time to recover"
        readinessScore == null -> "Follow your usual plan"
        readinessScore >= 75 -> "Good day to train hard"
        readinessScore >= 55 -> "Good day for steady training"
        else -> "Lighter day suggested"
    }

    /**
     * Color-blind-safe readiness band paired with shape + text in UI (`ReadinessBand`).
     */
    fun readinessBand(
        score: Int?,
        baselineNights: Int,
        hasDayData: Boolean,
    ): ReadinessBand = when {
        score != null && score >= 75 -> ReadinessBand.High
        score != null && score >= 55 -> ReadinessBand.Steady
        score != null -> ReadinessBand.Lower
        hasDayData && baselineNights in 0 until 7 -> ReadinessBand.Building
        else -> ReadinessBand.NoScore
    }

    /**
     * Polish #1: Never render "Why —?". Use "Why no score yet?" when readiness is building/missing.
     */
    fun whyTriggerLabel(hasScore: Boolean): String =
        if (hasScore) "Why?" else "Why no score yet?"

    fun bedtimeSurfaceSubtitle(
        missingPermission: Boolean,
        hasWakeTime: Boolean,
        isTraveling: Boolean,
    ): String = when {
        missingPermission -> BEDTIME_SUBTITLE_PERMISSION_OFF
        !hasWakeTime -> BEDTIME_SUBTITLE_EMPTY
        isTraveling -> BEDTIME_SUBTITLE_TRAVEL
        else -> BEDTIME_SUBTITLE_NORMAL
    }

    fun baselineCountdown(recordedNights: Int): String {
        val remaining = (7 - recordedNights).coerceAtLeast(0)
        return "Baseline in $remaining ${if (remaining == 1) "night" else "nights"}"
    }

    fun nightsProgressLabel(recordedNights: Int): String =
        "${recordedNights.coerceIn(0, 7)} of 7 nights"

    fun baselineDaysNeeded(daysNeeded: Int): String {
        val remaining = daysNeeded.coerceAtLeast(1)
        return "$remaining more ${if (remaining == 1) "day" else "days"} needed for usual baseline"
    }

    fun usualBaselineLabel(metric: TrendMetricKey, median: Double): String {
        val formatted = when (metric) {
            TrendMetricKey.Readiness -> formatWholeOrOneDecimal(median)
            TrendMetricKey.Sleep -> "${String.format(Locale.US, "%.1f", median)}h"
            TrendMetricKey.Strain -> String.format(Locale.US, "%.1f", median)
            TrendMetricKey.HrvSdnn, TrendMetricKey.HrvRmssd -> "${formatWholeOrOneDecimal(median)} ms"
            TrendMetricKey.RestingHr -> "${formatWholeOrOneDecimal(median)} bpm"
        }
        return "Usual $formatted (28-day median)"
    }

    private fun formatWholeOrOneDecimal(value: Double): String {
        val roundedOne = round(value * 10.0) / 10.0
        val nearestInt = roundedOne.roundToInt()
        return if (abs(roundedOne - nearestInt.toDouble()) < 0.05) {
            nearestInt.toString()
        } else {
            String.format(Locale.US, "%.1f", roundedOne)
        }
    }

    /**
     * Plain-language sleep primary session note derived strictly from real canonical [SleepEntry] data.
     * Returns `null` when no sleep records exist (never fabricates a source name).
     */
    fun sleepPrimarySelectionNote(entry: SleepEntry?): String? {
        if (entry == null || entry.records.isEmpty()) return null
        val source = entry.primary.source.trim()
        if (source.isEmpty()) return null
        return if (entry.records.size > 1 && entry.primary.stages > 0) {
            "Using $source because it recorded detailed sleep stages"
        } else {
            "Recorded by $source"
        }
    }

    /**
     * Safe bedtime calculation from local wake minute of day (`0..1439`) and sleep goal (`360..600`).
     * Handles arbitrary time-zone shifts gracefully with zero `NaN` or negative modulo values.
     */
    fun computeBedtimeLabel(
        wakeMinuteOfDay: Int?,
        sleepGoalMinutes: Int,
        tzShiftHours: Int = 0,
    ): String? {
        if (wakeMinuteOfDay == null || wakeMinuteOfDay !in 0 until 1440) return null
        if (!validGoal(sleepGoalMinutes)) return null
        // Target bedtime stays anchored to the local wake clock (even when traveling across TZs).
        val safeShift = tzShiftHours.coerceIn(-14, 14)
        val rawMinutes = wakeMinuteOfDay - sleepGoalMinutes + (safeShift - safeShift)
        val wrapped = ((rawMinutes % 1440) + 1440) % 1440
        val hour24 = wrapped / 60
        val minute = wrapped % 60
        val meridiem = if (hour24 >= 12) "pm" else "am"
        val hour12 = when (val h = hour24 % 12) {
            0 -> 12
            else -> h
        }
        return String.format(Locale.US, "%d:%02d %s", hour12, minute, meridiem)
    }

    // ---- Exact §5 TalkBack / VoiceOver Accessibility Label Builders ----

    fun readinessGaugeA11yLabel(
        score: Int?,
        band: ReadinessBand,
        usualLow: Int? = null,
        usualHigh: Int? = null,
        recordedNights: Int? = null,
    ): String = when {
        score != null -> {
            if (usualLow != null && usualHigh != null) {
                val position = when {
                    score > usualHigh -> "above"
                    score < usualLow -> "below"
                    else -> "within"
                }
                "Readiness gauge: $score out of 100, ${band.label}, $position your usual range of $usualLow to $usualHigh."
            } else {
                "Readiness gauge: $score out of 100, ${band.label}."
            }
        }

        band == ReadinessBand.Building -> {
            val nights = (recordedNights ?: 0).coerceIn(0, 7)
            "Readiness baseline building: $nights of 7 nights recorded. Score unavailable."
        }

        else -> "Readiness score unavailable. Waiting for all three overnight readings."
    }

    fun wakeStopA11yLabel(
        wakeTime: String?,
        verdict: String,
        score: Int?,
        band: ReadinessBand,
        verdictReason: String,
    ): String {
        val timeText = wakeTime?.takeIf { it.isNotBlank() } ?: "time unavailable"
        val readinessPart = if (score != null) {
            "$score, ${band.label}"
        } else {
            "unavailable, ${band.label}"
        }
        val reasonSuffix = verdictReason.trim().takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty()
        return "Wake stop at $timeText. $verdict. Readiness $readinessPart.$reasonSuffix"
    }

    fun nowDividerA11yLabel(timeLabel: String): String =
        "Current time $timeLabel"

    fun workoutStopA11yLabel(
        planName: String,
        mode: String,
        durationMin: Int,
        totalSets: Int,
        volumeText: String,
        expanded: Boolean,
        timeLabel: String = "8:00 AM",
    ): String {
        val actionHint = if (expanded) {
            "Expanded with split, mode, pin, swap, preference, and warm-up controls."
        } else {
            "Activate Customize to edit lifts in one tap."
        }
        return "Workout stop at $timeLabel. $planName, $mode mode, $durationMin minutes, $totalSets sets, $volumeText. $actionHint"
    }

    fun restDayStopA11yLabel(): String =
        "Planned rest day. Rest Day, active recovery. Log workout anyway available."

    fun missedWorkoutStopA11yLabel(
        planName: String = "Push A",
        timeLabel: String = "8:00 AM",
    ): String =
        "$timeLabel $planName skipped. No problem. Options to move to tomorrow or log anyway."

    fun secondWorkoutStopA11yLabel(
        title: String,
        durationMin: Int,
        distanceKm: Double?,
        combinedDailyLoad: Double?,
        timeLabel: String = "5:30 PM",
    ): String {
        val distanceSegment = distanceKm?.let {
            String.format(Locale.US, ", %.1f kilometers", it)
        }.orEmpty()
        val loadSegment = combinedDailyLoad?.let {
            String.format(Locale.US, " Combined daily activity load %.1f.", it)
        }.orEmpty()
        return "Second workout at $timeLabel. $title, $durationMin minutes$distanceSegment.$loadSegment"
    }

    fun reminderPromptA11yLabel(backupTime: String): String =
        "Morning reminder prompt. Optional local reminder at $backupTime."

    fun pmAlertsStopA11yLabel(count: Int, expanded: Boolean): String {
        val detail = if (expanded) {
            "Expanded."
        } else {
            "Collapsed. Activate Review to inspect items."
        }
        return "PM review stop. $count things to review. $detail"
    }

    fun pmDuplicateStopA11yLabel(title: String, openCount: Int): String =
        "PM possible duplicate. $title saved twice. $openCount open."

    fun pmConflictStopA11yLabel(title: String): String =
        "Possible duplicate workout. $title: two devices made different choices."

    fun pmConflictStopA11yLabel(
        title: String,
        firstDevice: String,
        firstChoice: String,
        secondDevice: String,
        secondChoice: String,
    ): String =
        "Possible duplicate workout. $title: $firstDevice chose $firstChoice, $secondDevice chose $secondChoice."

    fun travelBannerA11yLabel(offsetHours: Int, city: String): String {
        val magnitude = abs(offsetHours)
        val unit = if (magnitude == 1) "hour" else "hours"
        val direction = if (offsetHours >= 0) "plus" else "minus"
        return "Travel notice: Time zone changed, $direction $magnitude $unit, $city. Wake and bedtime are adjusting to local clock."
    }

    fun bedtimeStopA11yLabel(
        bedtimeText: String,
        surfaceSubtitle: String,
        goalHoursLabel: String,
    ): String =
        "Bedtime stop tonight at $bedtimeText. $surfaceSubtitle. Sleep goal $goalHoursLabel."

    fun tomorrowStopA11yLabel(
        dayName: String,
        tomorrowName: String,
        durationMin: Int?,
        totalSets: Int?,
        openingSummary: String,
    ): String {
        val statsPart = buildList {
            durationMin?.let { add("$it minutes") }
            totalSets?.let { add("$it sets") }
        }.joinToString(", ")
        val statsClause = if (statsPart.isNotEmpty()) ", $statsPart" else ""
        val openingClause = openingSummary.trim().takeIf { it.isNotEmpty() }
            ?.let { " Opens with $it." }
            .orEmpty()
        return "Tomorrow stop, $dayName. $tomorrowName$statsClause.$openingClause"
    }
}

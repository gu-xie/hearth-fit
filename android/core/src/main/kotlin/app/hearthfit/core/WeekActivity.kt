package app.hearthfit.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.roundToInt

enum class WeekActivity(val title: String, val glyph: String) {
    Push("Push", "↑"), Pull("Pull", "↙"), Legs("Legs", "▲"), Upper("Upper", "◇"), Lower("Lower", "▽"),
    FullBody("Full body", "✦"), Cardio("Cardio", "♥"), Rest("Rest", "☾");

    val isStrength get() = this != Cardio && this != Rest

    companion object {
        private val walkTitle = Regex("""\bwalk(?:ing)?\b""", RegexOption.IGNORE_CASE)
        private val hikeTitle = Regex("""\bhik(?:e|ing)\b""", RegexOption.IGNORE_CASE)
        private const val walkingMetersPerSecond = 2.0

        // Use the original exercise type when available. Older imports and unified
        // recordings may only have a title to distinguish hikes from other workouts.
        fun from(workout: HealthWorkout): WeekActivity = when (workout.activity) {
            HealthWorkout.Activity.strength, HealthWorkout.Activity.core -> FullBody
            HealthWorkout.Activity.walk, HealthWorkout.Activity.other -> Rest
            HealthWorkout.Activity.legs -> if (workout.hiking ?: hikeTitle.containsMatchIn(workout.title)) {
                hikeActivity(workout.distanceMeters, workout.duration)
            } else Cardio
            else -> Cardio
        }

        fun fromRecording(title: String, distanceMeters: Double?, seconds: Double?): WeekActivity = when {
            walkTitle.containsMatchIn(title) -> Rest
            hikeTitle.containsMatchIn(title) -> hikeActivity(distanceMeters, seconds)
            else -> Cardio
        }

        private fun hikeActivity(meters: Double?, seconds: Double?): WeekActivity {
            if (meters == null || !meters.isFinite() || seconds == null || !seconds.isFinite() || seconds <= 0) return Rest
            return if (meters / seconds > walkingMetersPerSecond) Cardio else Rest
        }

        fun from(group: TrainingGroup) = when (group) {
            TrainingGroup.push -> from(Split.push)
            TrainingGroup.pull -> from(Split.pull)
            TrainingGroup.legs -> from(Split.legs)
            TrainingGroup.core -> null // Core is tracked separately from split goals.
        }

        fun from(split: Split) = when (split) {
            Split.push -> Push
            Split.pull -> Pull
            Split.legs -> Legs
            Split.upper -> Upper
            Split.lower -> Lower
            Split.full, Split.light, Split.fresh -> FullBody
        }
    }
}

enum class WeekDayKind(val title: String) {
    Strength("Strength"), Cardio("Cardio"), Mixed("Mixed"), Rest("Rest"),
    Missing("No data"), Planned("Not logged"), Ahead("Ahead");

    val isRecorded get() = this != Missing && this != Planned && this != Ahead
}

data class WeekDayReadings(
    val steps: Int? = null,
    val activeMinutes: Int? = null,
    val sleepMinutes: Int? = null,
    val recovery: Int? = null,
    val planned: Boolean = false,
    val canonicalStrain: Double? = null,
)

data class WeekSession(
    val activity: WeekActivity,
    val name: String,
    val minutes: Int,
    val strain: Double,
)

data class WeekActivityDay(
    val date: LocalDate,
    val timeline: TodayTimelineSnapshot,
    val readings: WeekDayReadings,
    val sessions: List<WeekSession>,
    val sets: Int,
    val inProgress: Boolean = false,
    val future: Boolean = false,
    val workouts: List<HealthWorkout> = emptyList(),
) {
    val strength = sessions.filter { it.activity.isStrength }.sumOf { it.strain }
    val nonStrength = sessions.filterNot { it.activity.isStrength }.sumOf { it.strain } +
        (readings.steps ?: 0).coerceAtLeast(0) / 1000.0
    val total = readings.canonicalStrain ?: (strength + nonStrength)
    val target = TodayScorecardConfig.strainTarget(readings.recovery)
    val minutes = maxOf(readings.activeMinutes ?: 0, sessions.sumOf { it.minutes })
    val active = minutes > 0 || sets > 0 || total > 0
    val kind = WeekClassifier.classify(sessions.map { it.activity }, readings, future)
    val strengthActivity = sessions.firstOrNull { it.activity.isStrength }?.activity
    val cardioActivity = WeekActivity.Cardio.takeIf { sessions.any { it.activity == WeekActivity.Cardio } }
    val activity = when (kind) {
        WeekDayKind.Rest -> WeekActivity.Rest
        WeekDayKind.Cardio -> WeekActivity.Cardio
        else -> strengthActivity
    }
}

object WeekClassifier {
    const val recoveryFloor = 40
    const val historyDays = 14

    // Strain measures all movement. Only actual workouts determine the training day.
    fun classify(
        activities: List<WeekActivity>, readings: WeekDayReadings = WeekDayReadings(), future: Boolean = false,
    ): WeekDayKind {
        if (future) return WeekDayKind.Ahead
        if (activities.isEmpty() && readings.steps == null && readings.activeMinutes == null &&
            readings.sleepMinutes == null && readings.recovery == null) {
            return if (readings.planned) WeekDayKind.Planned else WeekDayKind.Missing
        }
        return classify(lifting = activities.any { it.isStrength }, aerobic = WeekActivity.Cardio in activities)
    }

    fun classify(lifting: Boolean, aerobic: Boolean): WeekDayKind = when {
        lifting && aerobic -> WeekDayKind.Mixed
        lifting -> WeekDayKind.Strength
        aerobic -> WeekDayKind.Cardio
        else -> WeekDayKind.Rest
    }

    fun suggest(history: List<WeekDayKind>, recovery: Int?, nextSplit: Split): WeekActivity? {
        if (recovery != null && recovery < recoveryFloor) return WeekActivity.Rest
        val days = history.takeLast(historyDays)
        if (days.count { it.isRecorded } < 3) return null
        // Keep gaps in the series. A missing day is never evidence of a rest day.
        val matches = days.zipWithNext().mapNotNull { (previous, next) ->
            next.takeIf { previous == days.last() && previous.isRecorded && next.isRecorded }
        }
        val counts = matches.groupingBy { it }.eachCount()
        return when (matches.asReversed().maxByOrNull { counts.getValue(it) }) {
            WeekDayKind.Rest -> WeekActivity.Rest
            WeekDayKind.Cardio -> WeekActivity.Cardio
            else -> WeekActivity.from(nextSplit)
        }
    }
}

class WeekActivitySummary(
    date: LocalDate,
    now: Instant,
    sessions: List<TrainingSession>,
    active: TrainingSession? = null,
    imports: List<HealthWorkout>,
    readings: Map<LocalDate, WeekDayReadings> = emptyMap(),
    nextSplit: Split,
    zone: ZoneId = ZoneId.systemDefault(),
    weekFields: WeekFields = WeekFields.of(Locale.getDefault()),
    distanceUnit: DistanceUnit = DistanceUnit.miles,
    canonical: Boolean = false,
    setsByDay: Map<LocalDate, Int> = emptyMap(),
) {
    val days: List<WeekActivityDay>
    val suggestion: WeekActivity?
    val tomorrow = now.atZone(zone).toLocalDate().plusDays(1)
    val lastTrainedDaysAgo: Int?
    val selectedDate: LocalDate
    val activeDays get() = days.count { it.active }

    init {
        val today = now.atZone(zone).toLocalDate()
        val start = startOfWeek(date, weekFields)
        val dates = (0L..6L).map(start::plusDays)
        val current = today in dates
        val recent = if (current) (WeekClassifier.historyDays - 1 downTo 0).map { today.minusDays(it.toLong()) }
            else emptyList()
        val all = sessions + listOfNotNull(active)
        val byDay = all.groupBy { (it.finishedAt ?: it.startedAt).atZone(zone).toLocalDate() }
        val standalone = if (canonical) imports else HealthMatches(all, HealthWorkout.visible(imports, now)).standalone
        val byStart = standalone.groupBy { it.startedAt.atZone(zone).toLocalDate() }
        val result = (dates + recent).distinct().associateWith { day ->
            val future = day > today
            val local = if (future) emptyList() else byDay[day].orEmpty()
            val workouts = if (future) emptyList() else byStart[day].orEmpty()
            val signals = readings[day]?.takeUnless { future } ?: WeekDayReadings()
            val timeline = TodayTimelineBuilder.build(
                now = if (day == today) now else day.atStartOfDay(zone).toInstant(),
                sessions = local, importedWorkouts = workouts, stepsToday = signals.steps, zone = zone, unit = distanceUnit,
            )
            val entries = if (canonical) workouts.map { w ->
                WeekSession(WeekActivity.from(w), w.title, (w.duration / 60).roundToInt(),
                    w.duration / 60 * requireNotNull(w.effortScore) / 5)
            }.toMutableList() else timeline.pastItems.mapNotNull { item ->
                val type = item.activity ?: return@mapNotNull null
                val session = local.firstOrNull { it.id == item.sessionId }
                if (session != null) {
                    WeekSession(type, type.title, (session.elapsed / 60).roundToInt(), item.strainContribution)
                } else {
                    val workout = workouts.firstOrNull { it.id == item.importedWorkoutId } ?: return@mapNotNull null
                    val name = when {
                        type.isStrength -> "Strength"
                        workout.activity == HealthWorkout.Activity.legs || workout.activity == HealthWorkout.Activity.other ->
                            workout.title.replaceFirstChar { it.uppercaseChar() }
                        else -> workout.activity.name.replaceFirstChar { it.uppercaseChar() }
                    }
                    WeekSession(type, name, (workout.duration / 60).roundToInt(), item.strainContribution)
                }
            }.toMutableList()
            val running = day == today && active != null
            if (running && active.completed.isEmpty()) {
                val type = WeekActivity.from(active.plan.split)
                entries.add(WeekSession(type, type.title, 0, 0.0))
            }
            WeekActivityDay(day, timeline, signals, entries, (setsByDay[day] ?: 0) + local.sumOf { it.workingSets.size }, running, future, workouts)
        }
        days = dates.map(result::getValue)
        selectedDate = days.lastOrNull { it.active || it.inProgress }?.date ?: if (current) today else dates.last()
        suggestion = if (current) WeekClassifier.suggest(
            recent.map { result.getValue(it).kind }, readings[today]?.recovery, nextSplit,
        ) else null
        lastTrainedDaysAgo = suggestion?.takeIf { it.isStrength }?.let { activity ->
            recent.asReversed().indexOfFirst { date ->
                result.getValue(date).sessions.any { it.activity == activity }
            }.takeIf { it >= 0 }
        }
    }
}

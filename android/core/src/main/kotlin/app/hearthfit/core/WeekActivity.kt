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
        fun from(workout: HealthWorkout) = when (workout.activity) {
            HealthWorkout.Activity.strength, HealthWorkout.Activity.core -> FullBody
            else -> Cardio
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
    Strength("Strength"), Cardio("Cardio"), Mixed("Mixed"), Light("Light"), Rest("Rest"),
    Missing("No data"), Planned("Not logged"), Ahead("Ahead");

    val isRecorded get() = this != Missing && this != Planned && this != Ahead
}

data class WeekDayReadings(
    val steps: Int? = null,
    val activeMinutes: Int? = null,
    val sleepMinutes: Int? = null,
    val recovery: Int? = null,
    val planned: Boolean = false,
)

data class WeekSession(
    val activity: WeekActivity,
    val name: String,
    val minutes: Int,
    val strain: Double,
    val walk: Boolean = false,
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
    val cardio = sessions.filter { it.activity == WeekActivity.Cardio }.sumOf { it.strain } +
        (readings.steps ?: 0).coerceAtLeast(0) / 1000.0
    val total = strength + cardio
    val target = TodayScorecardConfig.strainTarget(readings.recovery)
    val minutes = maxOf(readings.activeMinutes ?: 0, sessions.sumOf { it.minutes })
    val active = minutes > 0 || sets > 0 || total > 0
    val kind = WeekClassifier.classify(strength, cardio, minutes, sessions, readings, future)
    val strengthActivity = sessions.firstOrNull { it.activity.isStrength }?.activity
    val cardioActivity = WeekActivity.Cardio.takeIf { cardio > 0 }
    val activity = when (kind) {
        WeekDayKind.Rest -> WeekActivity.Rest
        WeekDayKind.Light, WeekDayKind.Cardio -> WeekActivity.Cardio
        else -> strengthActivity
    }
}

object WeekClassifier {
    const val dominantShare = 0.60
    const val lightMinutes = 20
    const val cardioLoad = 3.0
    const val recoveryFloor = 40
    const val historyDays = 14

    fun classify(
        strength: Double, cardio: Double, minutes: Int, sessions: List<WeekSession>,
        readings: WeekDayReadings, future: Boolean = false,
    ): WeekDayKind {
        val lifting = sessions.any { it.activity.isStrength }
        val aerobic = sessions.any { it.activity == WeekActivity.Cardio }
        val total = strength + cardio
        return when {
            future -> WeekDayKind.Ahead
            lifting && aerobic -> WeekDayKind.Mixed
            aerobic && sessions.all { it.walk } -> WeekDayKind.Light
            sessions.isEmpty() && total == 0.0 && minutes == 0 && readings.steps == null &&
                readings.activeMinutes == null && readings.sleepMinutes == null && readings.recovery == null ->
                if (readings.planned) WeekDayKind.Planned else WeekDayKind.Missing
            total > 0 && strength >= dominantShare * total -> WeekDayKind.Strength
            total > 0 && cardio >= dominantShare * total && (aerobic || cardio >= cardioLoad) -> WeekDayKind.Cardio
            strength > 0 && cardio > 0 && maxOf(strength, cardio) < dominantShare * total -> WeekDayKind.Mixed
            lifting -> WeekDayKind.Strength
            aerobic -> WeekDayKind.Cardio
            minutes >= lightMinutes -> WeekDayKind.Light
            else -> WeekDayKind.Rest
        }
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
            WeekDayKind.Cardio, WeekDayKind.Light -> WeekActivity.Cardio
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
        val standalone = HealthMatches(all, HealthWorkout.visible(imports, now)).standalone
        val byStart = standalone.groupBy { it.startedAt.atZone(zone).toLocalDate() }
        val result = (dates + recent).distinct().associateWith { day ->
            val future = day > today
            val local = if (future) emptyList() else byDay[day].orEmpty()
            val workouts = if (future) emptyList() else byStart[day].orEmpty()
            val signals = readings[day]?.takeUnless { future } ?: WeekDayReadings()
            val timeline = TodayTimelineBuilder.build(
                now = if (day == today) now else day.atStartOfDay(zone).toInstant(),
                sessions = local, importedWorkouts = workouts, stepsToday = signals.steps, zone = zone,
            )
            val entries = timeline.pastItems.mapNotNull { item ->
                val session = local.firstOrNull { it.id == item.sessionId }
                if (session != null) {
                    val type = WeekActivity.from(session.plan.split)
                    WeekSession(type, type.title, (session.elapsed / 60).roundToInt(), item.strainContribution)
                } else {
                    val workout = workouts.firstOrNull { it.id == item.importedWorkoutId } ?: return@mapNotNull null
                    val type = WeekActivity.from(workout)
                    val walk = workout.activity == HealthWorkout.Activity.walk
                    WeekSession(
                        type,
                        if (type.isStrength) "Strength" else workout.activity.name.replaceFirstChar { it.uppercaseChar() },
                        (workout.duration / 60).roundToInt(), item.strainContribution, walk,
                    )
                }
            }.toMutableList()
            val running = day == today && active != null
            if (running && active.completed.isEmpty()) {
                val type = WeekActivity.from(active.plan.split)
                entries.add(WeekSession(type, type.title, 0, 0.0))
            }
            WeekActivityDay(day, timeline, signals, entries, local.sumOf { it.workingSets.size }, running, future, workouts)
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

package app.hearthfit.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal fun startOfWeek(date: LocalDate, weekFields: WeekFields): LocalDate {
    val first = weekFields.firstDayOfWeek.value
    val offset = ((date.dayOfWeek.value - first) + 7) % 7
    return date.minusDays(offset.toLong())
}

/**
 * Reuse the lifts actually trained. Missing equipment or a later exclusion
 * removes a lift. A change of unit or range clears its suggested weight.
 */
data class SessionReplay(
    val exercises: List<Exercise>,
    val skipped: List<Exercise>,
    val loads: Map<Exercise, Double>,
    val supersetIDs: Map<Exercise, UUID>
) {
    companion object {
        operator fun invoke(
            session: TrainingSession,
            gym: Gym,
            preferences: Map<Exercise, Preference>
        ): SessionReplay {
            val performed = session.completed.map { it.exercise }.toSet()
            val orderedLifts = session.plan.lifts.filter { it.exercise in performed }

            fun isEligible(exercise: Exercise): Boolean {
                return gym.supports(exercise) &&
                    preferences[exercise] != Preference.excluded &&
                    !(session.plan.split == Split.light && exercise.heavy)
            }

            val keptLifts = orderedLifts.filter { isEligible(it.exercise) }
            val exercises = keptLifts.map { it.exercise }
            val skipped = orderedLifts.map { it.exercise }.filter { !isEligible(it) }

            val pairs = LinkedHashMap<Exercise, UUID>()
            var i = 0
            while (i < keptLifts.size) {
                val id = keptLifts[i].supersetID
                if (id != null && i + 1 < keptLifts.size && keptLifts[i + 1].supersetID == id) {
                    pairs[keptLifts[i].exercise] = id
                    pairs[keptLifts[i + 1].exercise] = id
                    i += 2
                } else {
                    i += 1
                }
            }

            val values = LinkedHashMap<Exercise, Double>()
            for (lift in exercises) {
                val work = session.workingSets.filter { it.exercise == lift }
                val top = work.maxOfOrNull { it.actual.load } ?: continue
                val range = gym.range(lift)
                if (range != null) {
                    if (session.plan.gym.unit == gym.unit && range.contains(top)) {
                        values[lift] = top
                    }
                } else if (lift.allowsAddedWeight && top > 0.0) {
                    if (session.plan.gym.unit == gym.unit && gym.allowsAddedWeight(top)) {
                        values[lift] = top
                    } else if (session.plan.gym.unit != gym.unit) {
                        val converted = session.plan.gym.unit.convert(top, gym.unit)
                        val step = gym.addedWeightStep
                        val snapped = min(gym.addedWeightMaximum, floor(converted / step + 1e-8) * step)
                        if (snapped > 0.0 && gym.allowsAddedWeight(snapped)) {
                            values[lift] = snapped
                        }
                    }
                }
            }

            return SessionReplay(
                exercises = exercises,
                skipped = skipped,
                loads = values,
                supersetIDs = pairs
            )
        }
    }
}

data class BarbellPreparation(
    val change: String,
    val breakdown: String?
)

private fun formatFraction3(value: Double): String {
    if (!value.isFiniteDouble()) return "0"
    val rounded = (value * 1000.0).swiftRounded() / 1000.0
    val formatted = String.format(Locale.US, "%.3f", rounded)
    return formatted.trimEnd('0').trimEnd('.')
}

/**
 * Use the last actual bar weight for the current exercise, including any edits.
 * This is a mass difference for each side, independent of the gym's individual plates.
 */
fun TrainingSession.changePerSide(to: Double): Double? {
    val nextPos = next ?: return null
    val lift = plan.lifts[nextPos.lift].exercise
    if (Equipment.barbell !in lift.gear || plan.gym.range(lift)?.contains(to) != true) return null
    val previous = completed.lastOrNull { it.exercise == lift }?.actual?.load ?: plan.gym.bar.minimum
    return (to - previous) / 2.0
}

/**
 * Use the same plate layout for the target and the next change, even when
 * more than one combination makes the same total.
 */
fun TrainingSession.barbellPreparation(to: Double): BarbellPreparation? {
    val nextPos = next ?: return null
    val delta = changePerSide(to) ?: return null
    val gym = plan.gym
    val previous = completed.lastOrNull { it.exercise == nextPos.exercise }?.actual?.load
    val solver = BarbellPlateMath.Solver(
        gym.bar.minimum,
        gym.effectiveBarPlates,
        max(previous ?: gym.bar.minimum, to),
        gym.barPlatePairs
    )
    val target = solver.platesPerSide(to)
    val breakdown = target?.let { gym.plateBreakdownLabel(it) }
    if (abs(delta) < 1e-7) {
        return BarbellPreparation(
            change = if (previous == null) "Start with the empty bar" else "Keep the same weight",
            breakdown = breakdown
        )
    }
    val unit = gym.unit.rawValue
    val before = solver.platesPerSide(previous ?: gym.bar.minimum)
    if (before == null || target == null) {
        // A legacy custom weight list may have no matching plate inventory.
        val amount = formatFraction3(abs(delta))
        return BarbellPreparation(
            change = "${if (delta > 0.0) "Add" else "Remove"} $amount $unit per side",
            breakdown = breakdown
        )
    }
    val add = target.toMutableList()
    val remove = mutableListOf<Double>()
    for (plate in before) {
        val index = add.indexOf(plate)
        if (index >= 0) {
            add.removeAt(index)
        } else {
            remove.add(plate)
        }
    }
    val action = when {
        remove.isEmpty() -> "Add ${Gym.plateList(add)}"
        add.isEmpty() -> "Remove ${Gym.plateList(remove)}"
        else -> "Swap ${Gym.plateList(remove)} for ${Gym.plateList(add)}"
    }
    return BarbellPreparation(change = "$action $unit per side", breakdown = breakdown)
}

data class TrainingDay(
    val date: LocalDate,
    val sets: Map<TrainingGroup, Int> = emptyMap()
) {
    val id: LocalDate
        get() = date

    val total: Int
        get() = sets.values.sum()
}

/**
 * The grid, detail view and goal counts all use set timestamps. A session
 * crossing midnight or a calendar boundary can contribute to two days.
 */
data class TrainingWeek(
    val days: List<TrainingDay>,
    val totals: Map<TrainingGroup, Int>,
    val goals: Map<TrainingGroup, Int>
) {
    val target: Int
        get() = goals.values.sum()

    val credited: Int
        get() = TrainingGroup.entries.sumOf { min(totals[it] ?: 0, goals[it] ?: 0) }

    companion object {
        operator fun invoke(
            log: TrainingLog,
            at: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
            weekFields: WeekFields = WeekFields.of(Locale.getDefault())
        ): TrainingWeek {
            val goals = log.weeklyGoal
            val startDay = startOfWeek(at.atZone(zone).toLocalDate(), weekFields)
            val weekStartInstant = startDay.atStartOfDay(zone).toInstant()
            val dayDates = (0 until 7).map { startDay.plusDays(it.toLong()) }
            val dayMaps = Array(7) { LinkedHashMap<TrainingGroup, Int>() }
            val indices = dayDates.withIndex().associate { (idx, date) -> date to idx }
            val totals = LinkedHashMap<TrainingGroup, Int>()

            val sessions = if (log.active != null) log.history + log.active else log.history
            for (session in sessions) {
                for (set in session.completed) {
                    if (set.actual.isWarmup || set.loggedAt.isBefore(weekStartInstant)) continue
                    val setDay = set.loggedAt.atZone(zone).toLocalDate()
                    val index = indices[setDay] ?: continue
                    val group = set.exercise.muscle.group
                    dayMaps[index][group] = (dayMaps[index][group] ?: 0) + 1
                    totals[group] = (totals[group] ?: 0) + 1
                }
            }

            val days = dayDates.mapIndexed { idx, date ->
                TrainingDay(date = date, sets = dayMaps[idx])
            }
            return TrainingWeek(days = days, totals = totals, goals = goals)
        }
    }
}

/**
 * Compare the same working-set number, regardless of how many warm-ups
 * either workout used. Never transfer an effort rating or auto-log a match.
 */
data class PriorSet(
    val target: SetTarget,
    val unit: WeightUnit,
    val date: Instant,
    val canMatch: Boolean
)

fun TrainingLog.previousWorkSet(session: TrainingSession): PriorSet? {
    val position = session.next ?: return null
    val lift = session.plan.lifts[position.lift]
    if (lift.sets[position.set].isWarmup) return null
    val number = lift.sets.take(position.set).count { !it.isWarmup }
    for (prior in history) {
        if (prior.id == session.id) continue
        val recorded = prior.workingSets.filter { it.exercise == lift.exercise }
        if (recorded.isEmpty()) continue
        // A shortened session has no comparison for its missing sets.
        if (number !in recorded.indices) return null
        val old = recorded[number]
        val target = old.actual
        val gym = session.plan.gym
        val range = gym.range(lift.exercise)
        val compatible = when {
            range != null -> prior.plan.gym.unit == gym.unit && range.contains(target.load)
            lift.exercise.allowsAddedWeight ->
                (prior.plan.gym.unit == gym.unit || target.load == 0.0) && gym.allowsAddedWeight(target.load)
            else -> target.load == 0.0
        }
        val withinLimit = target.load <= (lift.sets.maxOfOrNull { it.load } ?: 0.0) + 1e-7
        val fitsLightDay = session.plan.split != Split.light || target.reps <= lift.sets[position.set].reps
        return PriorSet(
            target = target,
            unit = prior.plan.gym.unit,
            date = old.loggedAt,
            canMatch = compatible && withinLimit && fitsLightDay
        )
    }
    return null
}

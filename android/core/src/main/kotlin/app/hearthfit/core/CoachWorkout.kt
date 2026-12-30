package app.hearthfit.core

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Local, reviewed workout changes. No network types, provider credentials,
 * transcripts or photos are ever part of a TrainingLog.
 */
@Serializable
data class CoachPriority(
    val split: Split,
    val exercise: Exercise,
) {
    data class Completion(val finished: Int, val planned: Int)

    val isValid: Boolean
        get() = (exercise.isCore || split.groups.contains(exercise.muscle.group)) &&
            !(exercise.heavy && split == Split.light)

    fun completion(inLog: TrainingLog): Completion {
        val recent = inLog.history.asSequence()
            .filter { it.plan.split == split && it.plan.lifts.lastOrNull()?.exercise == exercise }
            .take(4)
            .toList()
        val finished = recent.count { session ->
            session.workingSets.any { it.exercise == exercise }
        }
        return Completion(finished = finished, planned = recent.size)
    }
}

@Serializable
data class StationNote(
    @Serializable(with = UuidSerializer::class)
    val gymID: UUID,
    val exercise: Exercise,
    val station: String,
    val seat: Int,
    val grip: Grip,
) {
    data class ID(
        val gym: UUID,
        val exercise: Exercise,
        val station: String,
    )

    @Serializable
    enum class Grip(val rawValue: String) {
        @kotlinx.serialization.SerialName("inner")
        `inner`("inner"),
        middle("middle"),
        outer("outer"),
        neutral("neutral"),
        wide("wide"),
        narrow("narrow"),
    }

    val id: ID
        get() = ID(
            gym = gymID,
            exercise = exercise,
            station = station.trim { it.isWhitespace() }.lowercase(Locale.ROOT),
        )

    val isValid: Boolean
        get() = exercise.gear.any { it in MACHINE_EQUIPMENT } &&
            seat in 1..99 &&
            id.station.isNotEmpty() &&
            station.graphemeCount() <= 40 &&
            station.none { Character.isISOControl(it) }

    companion object {
        private val MACHINE_EQUIPMENT: Set<Equipment> = setOf(
            Equipment.chestPressMachine,
            Equipment.latPulldownMachine,
            Equipment.rowMachine,
            Equipment.legExtensionMachine,
            Equipment.legCurlMachine,
            Equipment.legPressMachine,
        )
    }
}

val TrainingLog.validCoachData: Boolean
    get() {
        val notes = stationNotes ?: emptyList()
        if (notes.size > 200) return false
        if (notes.map { it.id }.toSet().size != notes.size) return false
        if (!notes.all { note -> note.isValid && gyms.any { it.id == note.gymID } }) return false
        if (coachPriority?.isValid == false) return false
        val previous = temporaryGymReturnID ?: return true
        val currentGym = gym
        return active != null &&
            selectedGymID != previous &&
            gyms.any { it.id == previous } &&
            currentGym?.equipment == setOf(Equipment.dumbbells) &&
            currentGym.dumbbell.available != null &&
            notes.none { it.gymID == selectedGymID }
    }

fun TrainingLog.notes(forExercise: Exercise): List<StationNote> =
    (stationNotes ?: emptyList()).filter { it.gymID == selectedGymID && it.exercise == forExercise }

fun TrainingLog.saveStation(note: StationNote): TrainingLog {
    val currentGym = gym
    if (!note.isValid ||
        currentGym == null ||
        currentGym.id != note.gymID ||
        !currentGym.supports(note.exercise) ||
        temporaryGymReturnID != null
    ) {
        throw TrainingException(TrainingError.unsupported)
    }
    val remaining = (stationNotes ?: emptyList()).filterNot { it.id == note.id }
    if (remaining.size >= 200) {
        throw TrainingException(TrainingError.incompatibleFile)
    }
    return copy(stationNotes = listOf(note) + remaining)
}

fun TrainingLog.savingStation(note: StationNote): TrainingLog = saveStation(note)

fun TrainingLog.deleteStation(id: StationNote.ID): TrainingLog {
    val current = stationNotes ?: return this
    val remaining = current.filterNot { it.id == id }
    return copy(stationNotes = remaining.ifEmpty { null })
}

fun TrainingLog.deletingStation(id: StationNote.ID): TrainingLog = deleteStation(id)

/**
 * Stage the temporary gym and start atomically. Relaunches retain the
 * reviewed rack while the workout is active, including after a crash.
 */
fun TrainingLog.beginTravel(plan: WorkoutPlan, from: UUID, at: Instant): TrainingLog {
    if (active != null ||
        from != selectedGymID ||
        plan.gym.equipment != setOf(Equipment.dumbbells) ||
        plan.gym.dumbbell.available == null ||
        gyms.any { it.id == plan.gym.id }
    ) {
        throw TrainingException(TrainingError.invalidGym)
    }
    var copy = this
    copy = copy.savingGym(plan.gym)
    copy = copy.beginning(plan, at)
    return copy.copy(temporaryGymReturnID = from)
}

fun TrainingLog.beginningTravel(plan: WorkoutPlan, from: UUID, at: Instant): TrainingLog =
    beginTravel(plan, from, at)

data class CoachSet(
    val position: SetPosition,
    val previousSet: UUID?,
    val gym: Gym,
    val load: Double,
    val reps: Int,
    val effort: Int?,
) {
    companion object {
        fun create(
            session: TrainingSession,
            exercise: Exercise?,
            load: Double?,
            unit: WeightUnit?,
            reps: Int,
            effort: Int?,
        ): CoachSet {
            val next = session.next ?: throw TrainingException(TrainingError.staleSet)
            if (exercise != null && exercise != next.exercise) {
                throw TrainingException(TrainingError.staleSet)
            }
            if (unit != null && unit != session.plan.gym.unit) {
                throw TrainingException(TrainingError.invalidLoad)
            }
            val resolvedLoad = load ?: next.target.load
            if (reps !in 1..999) {
                throw TrainingException(TrainingError.invalidReps)
            }
            if (effort != null && effort !in 0..4) {
                throw TrainingException(TrainingError.invalidEffort)
            }
            if (!session.plan.gym.allowsLoad(resolvedLoad, next.exercise)) {
                throw TrainingException(TrainingError.invalidLoad)
            }
            return CoachSet(
                position = next,
                previousSet = session.completed.lastOrNull()?.id,
                gym = session.plan.gym,
                load = resolvedLoad,
                reps = reps,
                effort = effort,
            )
        }

        operator fun invoke(
            session: TrainingSession,
            exercise: Exercise?,
            load: Double?,
            unit: WeightUnit?,
            reps: Int,
            effort: Int?,
        ): CoachSet = create(session, exercise, load, unit, reps, effort)
    }

    fun record(inLog: TrainingLog, at: Instant): TrainingLog {
        if (inLog.active?.completed?.lastOrNull()?.id != previousSet || inLog.active?.plan?.gym != gym) {
            throw TrainingException(TrainingError.staleSet)
        }
        return inLog.recording(position, load, reps, effort, at)
    }
}

/**
 * Only rearrange unstarted single lifts. Moving a member of an existing
 * superset would silently split it. Undo uses the same validated operations.
 */
data class CoachPair(
    val workout: UUID,
    val before: WorkoutPlan,
    val completed: List<LoggedSet>,
    val index: Int,
    val first: Int,
    val second: Int,
) {
    @Serializable
    enum class Station(val rawValue: String) {
        cable("cable"),
        dumbbells("dumbbells"),
        bodyweight("bodyweight");

        fun permits(lift: Exercise): Boolean = when (this) {
            cable -> lift.gear.all { it == Equipment.highCable || it == Equipment.lowCable }
            dumbbells -> lift.gear.all { it == Equipment.dumbbells }
            bodyweight -> lift.gear.isEmpty()
        }
    }

    companion object {
        fun create(session: TrainingSession, station: Station): CoachPair {
            val start = session.firstUnstartedLiftIndex
            val lifts = session.plan.lifts
            val candidates = lifts.indices.filter {
                it >= start &&
                    lifts[it].supersetID == null &&
                    lifts[it].hasCanonicalWarmups &&
                    station.permits(lifts[it].exercise)
            }
            val a = candidates.firstOrNull {
                station == Station.bodyweight || lifts[it].exercise.gear.isNotEmpty()
            } ?: throw TrainingException(TrainingError.unsupported)
            val b = candidates.firstOrNull {
                it != a && (lifts[it].exercise.gear.isEmpty() ||
                    lifts[it].exercise.gear == lifts[a].exercise.gear)
            } ?: throw TrainingException(TrainingError.unsupported)
            return CoachPair(
                workout = session.id,
                before = session.plan,
                completed = session.completed,
                index = start,
                first = a,
                second = b,
            )
        }

        operator fun invoke(session: TrainingSession, station: Station): CoachPair =
            create(session, station)
    }

    private val secondAfterFirstMove: Int
        get() = if (second < first) second + 1 else second

    fun apply(to: TrainingLog): TrainingLog {
        if (to.active?.id != workout || to.active?.plan != before || to.active?.completed != completed) {
            throw TrainingException(TrainingError.staleSet)
        }
        var copy = to
        if (index != first) {
            copy = copy.movingActiveLift(first, index)
        }
        if (index + 1 != secondAfterFirstMove) {
            copy = copy.movingActiveLift(secondAfterFirstMove, index + 1)
        }
        copy = copy.togglingActiveSuperset(index)
        return copy
    }

    fun undo(inLog: TrainingLog, applied: WorkoutPlan): TrainingLog {
        if (inLog.active?.id != workout || inLog.active?.plan != applied || inLog.active?.completed != completed) {
            throw TrainingException(TrainingError.staleSet)
        }
        var copy = inLog.togglingActiveSuperset(index)
        if (index + 1 != secondAfterFirstMove) {
            copy = copy.movingActiveLift(index + 1, secondAfterFirstMove)
        }
        if (index != first) {
            copy = copy.movingActiveLift(index, first)
        }
        if (copy.active?.plan != before) {
            throw TrainingException(TrainingError.staleSet)
        }
        return copy
    }
}

class TravelRack private constructor(
    val unit: WeightUnit,
    val weights: List<Double>,
) {
    companion object {
        private val unitSuffixRegex = Regex("""\s*(?:lbs?|kgs?)$""")
        private val numericRegex = Regex("""^[0-9]{1,3}(?:\.[0-9]{1,2})?$""")

        fun create(unit: WeightUnit, weights: List<Double>): TravelRack {
            if (weights.size > 60) throw TrainingException(TrainingError.invalidGym)
            val values = LoadRange.exact(weights)?.available
                ?: throw TrainingException(TrainingError.invalidGym)
            return TravelRack(unit = unit, weights = values)
        }

        operator fun invoke(unit: WeightUnit, weights: List<Double>): TravelRack =
            create(unit, weights)

        /**
         * Extract candidates only. Never assume that a legible label means a
         * pair exists, infer a unit or treat arbitrary photo text as commands.
         */
        fun candidates(from: List<String>): List<Double> {
            val labels = from.take(120).mapNotNull { line ->
                val cleaned = line.lowercase(Locale.ROOT)
                    .trim { it.isWhitespace() }
                    .replace(unitSuffixRegex, "")
                    .replace(",", ".")
                if (!numericRegex.matches(cleaned)) return@mapNotNull null
                val value = cleaned.toDoubleOrNull() ?: return@mapNotNull null
                if (!value.isFiniteDouble() || value !in 0.25..300.0) return@mapNotNull null
                if (LoadRange.exact(listOf(value)) == null) return@mapNotNull null
                value
            }
            return labels.toSet().sorted().take(60)
        }
    }

    fun gym(): Gym {
        val range = LoadRange.exact(weights) ?: throw TrainingException(TrainingError.invalidGym)
        return Gym(
            name = "Travel rack",
            equipment = setOf(Equipment.dumbbells),
            unit = unit,
            dumbbell = range,
        )
    }

    override fun equals(other: Any?): Boolean =
        other is TravelRack && unit == other.unit && weights == other.weights

    override fun hashCode(): Int = 31 * unit.hashCode() + weights.hashCode()

    override fun toString(): String = "TravelRack(unit=$unit, weights=$weights)"
}

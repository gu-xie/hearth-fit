package app.hearthfit.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.util.Locale
import java.util.UUID

data class GuideClip(
    val exercise: Exercise,
    val angle: Int,
    val phase: Int?,
    val start: Double,
    val end: Double,
    val halfSpeed: Boolean,
) {
    companion object {
        fun create(
            guide: MovementGuide,
            phase: String?,
            angle: String?,
            halfSpeed: Boolean,
        ): GuideClip {
            val angleIndex = if (angle != null) {
                val idx = guide.angles.indexOfFirst { it.equals(angle, ignoreCase = true) }
                if (idx < 0) throw TrainingException(TrainingError.unsupported)
                idx
            } else {
                0
            }
            val phaseIndex: Int?
            val startSec: Double
            val endSec: Double
            if (phase != null && phase.lowercase(Locale.ROOT) !in setOf("full", "full rep")) {
                val idx = guide.phase.indexOfFirst { it.equals(phase, ignoreCase = true) }
                if (idx < 0 || idx !in guide.clock.frames.indices) {
                    throw TrainingException(TrainingError.unsupported)
                }
                phaseIndex = idx
                startSec = guide.clock.frames.take(idx).sum().toDouble() / guide.clock.fps.toDouble()
                endSec = guide.clock.frames.take(idx + 1).sum().toDouble() / guide.clock.fps.toDouble()
            } else {
                phaseIndex = null
                startSec = 0.0
                endSec = guide.clock.duration
            }
            return GuideClip(
                exercise = guide.id,
                angle = angleIndex,
                phase = phaseIndex,
                start = startSec,
                end = endSec,
                halfSpeed = halfSpeed,
            )
        }

        operator fun invoke(
            guide: MovementGuide,
            phase: String?,
            angle: String?,
            halfSpeed: Boolean,
        ): GuideClip = create(guide, phase, angle, halfSpeed)
    }
}

/**
 * The only boundary between the conversation and a write. Never accept a
 * network call ID as user confirmation. Every replacement has a new local ID.
 */
class CoachReview(
    val store: WorkoutStore,
    val recap: Split? = null,
    private val edited: Pair<SetPosition, SetTarget>? = null,
    private val guide: (Exercise) -> MovementGuide?,
) {
    sealed class Item {
        data class Plan(val plan: CoachPlan) : Item()
        data class Pair(val pair: CoachPair) : Item()
        data class Set(val set: CoachSet) : Item()
        data class Guide(val clip: GuideClip) : Item()
        data class Weight(val exercise: Exercise) : Item()
        data class Priority(val priority: CoachPriority) : Item()
        data class Rack(val labels: List<Double>, val unit: WeightUnit) : Item()
        data class Machine(val note: StationNote) : Item()
        data class Rest(
            val workout: UUID,
            val token: String,
            val until: Instant,
            val seconds: Int,
        ) : Item()
    }

    data class Proposal(
        val id: UUID = UUID.randomUUID(),
        val callID: String? = null,
        val item: Item,
    )

    private sealed class Undo {
        data class Set(val workout: UUID, val expected: LoggedSet) : Undo()
        data class Pair(val pair: CoachPair, val applied: WorkoutPlan) : Undo()
        data class Lineup(val plan: CoachPlan) : Undo()
        data class Priority(val priority: CoachPriority, val previous: CoachPriority?) : Undo()
        data class Machine(val value: StationNote, val previous: StationNote?) : Undo()
    }

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    private val _proposal = MutableStateFlow<Proposal?>(null)
    val proposalFlow: StateFlow<Proposal?> = _proposal.asStateFlow()
    val proposal: Proposal? get() = _proposal.value

    private val _notice = MutableStateFlow<String?>(null)
    val noticeFlow: StateFlow<String?> = _notice.asStateFlow()
    var notice: String?
        get() = _notice.value
        set(value) {
            if (_notice.value != value) {
                _notice.value = value
                bumpRevision()
            }
        }

    private var reversal: Undo? = null

    val canUndo: Boolean
        get() {
            val current = reversal ?: return false
            if (current is Undo.Set) {
                return store.log.active?.id == current.workout &&
                    store.log.active?.completed?.lastOrNull() == current.expected
            }
            return true
        }

    private fun bumpRevision() {
        _revision.value = _revision.value + 1L
    }

    fun displayedTarget(forPosition: SetPosition): SetTarget {
        val currentEdited = edited
        if (currentEdited == null || currentEdited.first != forPosition) return forPosition.target
        return currentEdited.second
    }

    fun discard() {
        _proposal.value = null
        _notice.value = null
        bumpRevision()
    }

    fun cancel(ids: List<String>) {
        val id = _proposal.value?.callID
        if (id != null && id in ids) {
            discard()
        }
    }

    fun propose(command: CoachCommand, callID: String? = null): GeminiLiveProtocol.Result {
        val previous = _proposal.value?.item
        discard()
        val log = store.log
        val current = log.active?.next?.exercise ?: store.exercises.firstOrNull()
        return try {
            val item: Item = when (command) {
                is CoachCommand.Reshape -> Item.Plan(store.coachPlan(command.request))

                is CoachCommand.Pair -> {
                    val session = log.active ?: throw TrainingException(TrainingError.staleSet)
                    Item.Pair(CoachPair.create(session, command.station))
                }

                is CoachCommand.DraftSet -> {
                    val session = log.active ?: throw TrainingException(TrainingError.staleSet)
                    val next = session.next ?: throw TrainingException(TrainingError.staleSet)
                    val prior = (previous as? Item.Set)?.set?.takeIf { it.position == next }
                    val load = command.weight ?: prior?.load ?: displayedTarget(next).load
                    Item.Set(
                        CoachSet.create(
                            session = session,
                            exercise = command.exercise,
                            load = load,
                            unit = command.unit,
                            reps = command.reps,
                            effort = command.reserve ?: prior?.effort,
                        ),
                    )
                }

                is CoachCommand.Guide -> {
                    val lift = command.exercise ?: current ?: throw TrainingException(TrainingError.unsupported)
                    val demo = guide(lift) ?: throw TrainingException(TrainingError.unsupported)
                    Item.Guide(GuideClip.create(demo, command.phase, command.angle, command.halfSpeed))
                }

                is CoachCommand.Explain -> {
                    val lift = command.exercise ?: current ?: throw TrainingException(TrainingError.unsupported)
                    Item.Weight(lift)
                }

                is CoachCommand.Prioritize -> {
                    val targetSplit = command.split ?: recap ?: log.active?.plan?.split ?: store.split
                    val priority = CoachPriority(split = targetSplit, exercise = command.exercise)
                    if (!priority.isValid || log.preferences[command.exercise] == Preference.excluded) {
                        throw TrainingException(TrainingError.unsupported)
                    }
                    Item.Priority(priority)
                }

                is CoachCommand.Rack -> {
                    val gym = log.gym ?: throw TrainingException(TrainingError.active)
                    if (log.active != null) throw TrainingException(TrainingError.active)
                    Item.Rack(command.pairs, command.unit ?: gym.unit)
                }

                is CoachCommand.Setup -> {
                    val gym = log.gym ?: throw TrainingException(TrainingError.unsupported)
                    if (!gym.supports(command.exercise) || log.temporaryGymReturnID != null) {
                        throw TrainingException(TrainingError.unsupported)
                    }
                    val note = StationNote(
                        gymID = gym.id,
                        exercise = command.exercise,
                        station = command.station,
                        seat = command.seat,
                        grip = command.grip,
                    )
                    if (!note.isValid) throw TrainingException(TrainingError.unsupported)
                    Item.Machine(note)
                }

                is CoachCommand.Rest -> {
                    val session = log.active ?: throw TrainingException(TrainingError.staleSet)
                    val token = session.currentRestToken ?: throw TrainingException(TrainingError.staleSet)
                    val end = session.restUntil ?: throw TrainingException(TrainingError.staleSet)
                    if (!end.isAfter(store.coachDate) || command.seconds !in setOf(-15, 0, 15)) {
                        throw TrainingException(TrainingError.staleSet)
                    }
                    Item.Rest(session.id, token, end, command.seconds)
                }

                CoachCommand.Discard -> return GeminiLiveProtocol.Result.discarded
            }
            _proposal.value = Proposal(callID = callID, item = item)
            bumpRevision()
            GeminiLiveProtocol.Result.review
        } catch (e: Exception) {
            _notice.value = when (command) {
                is CoachCommand.Pair -> "No compatible pair of unstarted lifts here. Check Plan for other moves."
                is CoachCommand.Guide -> "That view or phase isn’t available for this exercise. Try a full rep."
                is CoachCommand.Reshape -> "Can’t fit that request. Check pins, equipment, saved routines and available time."
                is CoachCommand.Rest -> "There’s no active rest to adjust."
                else -> e.message
            }
            bumpRevision()
            GeminiLiveProtocol.Result.unavailable
        }
    }

    /**
     * Only local controls can supply edits. The original workout, position,
     * gym and timer are checked again inside the transaction.
     */
    fun confirm(
        id: UUID,
        set: CoachSet? = null,
        machine: StationNote? = null,
        travel: TravelDraft? = null,
    ): Boolean {
        val currentProposal = _proposal.value
        if (currentProposal == null || currentProposal.id != id) return false
        return try {
            val result: String
            val undo: Undo?
            when (val item = currentProposal.item) {
                is Item.Plan -> {
                    store.applyCoachPlan(item.plan)
                    result = "Today’s plan is ready. Review weights before starting."
                    undo = Undo.Lineup(item.plan)
                }

                is Item.Pair -> {
                    if (!store.save { item.pair.apply(it) }) return false
                    val applied = store.log.active?.plan ?: return false
                    result = "Paired for this workout. Undo before starting the pair."
                    undo = Undo.Pair(item.pair, applied)
                }

                is Item.Set -> {
                    val value = set ?: item.set
                    if (item.set.position != value.position || item.set.gym != value.gym) {
                        throw TrainingException(TrainingError.staleSet)
                    }
                    val now = store.coachDate
                    if (!store.save { value.record(it, now) }) return false
                    val last = store.log.active?.completed?.lastOrNull() ?: return false
                    result = "Logged ${value.reps} reps of ${value.position.exercise.title}."
                    undo = Undo.Set(value.position.workout, last)
                }

                is Item.Priority -> {
                    val prior = store.log.coachPriority
                    if (!store.savePriority(item.priority)) {
                        throw TrainingException(TrainingError.unsupported)
                    }
                    result = "Saved for the next eligible ${item.priority.split.shortTitle} workout."
                    undo = Undo.Priority(item.priority, prior)
                }

                is Item.Machine -> {
                    val value = machine ?: item.note
                    if (value.gymID != item.note.gymID || value.exercise != item.note.exercise) {
                        throw TrainingException(TrainingError.invalidGym)
                    }
                    val old = store.log.stationNotes?.firstOrNull { it.id == value.id }
                    if (!store.save { it.saveStation(value) }) return false
                    result = "Setup saved at this gym."
                    undo = Undo.Machine(value, old)
                }

                is Item.Rest -> {
                    val active = store.log.active
                    if (active == null ||
                        active.id != item.workout ||
                        active.currentRestToken != item.token ||
                        active.restUntil != item.until ||
                        !item.until.isAfter(store.coachDate)
                    ) {
                        throw TrainingException(TrainingError.staleSet)
                    }
                    val ok = if (item.seconds == 0) store.skipRest() else store.adjustRest(item.seconds)
                    if (!ok) return false
                    result = if (store.log.active?.restUntil == null) "Rest ended." else "Rest adjusted."
                    undo = null
                }

                is Item.Rack -> {
                    if (travel == null || !store.startTravel(travel)) return false
                    result = "Travel workout started."
                    undo = null
                }

                is Item.Guide, is Item.Weight -> return false
            }
            _proposal.value = null
            _notice.value = result
            reversal = undo
            bumpRevision()
            true
        } catch (e: Exception) {
            _notice.value = e.message
            bumpRevision()
            false
        }
    }

    fun undo() {
        val currentReversal = reversal ?: return
        val ok: Boolean = when (currentReversal) {
            is Undo.Set -> canUndo && store.save { it.undoing() }

            is Undo.Pair -> store.save { currentReversal.pair.undo(it, currentReversal.applied) }

            is Undo.Lineup -> {
                val eligible = store.log.active == null &&
                    store.exercises == currentReversal.plan.exercises &&
                    store.minutes == currentReversal.plan.request.minutes &&
                    store.lineupChangeLabel != null
                if (eligible) store.undoLineupChange()
                eligible
            }

            is Undo.Priority -> {
                store.log.coachPriority == currentReversal.priority &&
                    store.savePriority(currentReversal.previous)
            }

            is Undo.Machine -> {
                store.log.stationNotes?.contains(currentReversal.value) == true && store.save { log ->
                    var next = log.deleteStation(currentReversal.value.id)
                    if (currentReversal.previous != null) {
                        next = next.saveStation(currentReversal.previous)
                    }
                    next
                }
            }
        }
        reversal = null
        _proposal.value = null
        _notice.value = if (ok) "Undone." else "The workout has changed. Check it before editing."
        bumpRevision()
    }
}

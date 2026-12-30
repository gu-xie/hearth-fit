import Foundation
import Observation

struct GuideClip: Equatable {
    let exercise: Exercise
    let angle: Int
    let phase: Int?
    let start: Double
    let end: Double
    let halfSpeed: Bool

    init(guide: MovementGuide, phase: String?, angle: String?, halfSpeed: Bool) throws {
        exercise = guide.id
        if let angle {
            guard let i = guide.angles.firstIndex(where: { $0.caseInsensitiveCompare(angle) == .orderedSame })
            else { throw TrainingError.unsupported }
            self.angle = i
        } else { self.angle = 0 }
        if let phase, !["full", "full rep"].contains(phase.lowercased()) {
            guard let i = guide.phase.firstIndex(where: { $0.caseInsensitiveCompare(phase) == .orderedSame }),
                  guide.clock.frames.indices.contains(i) else { throw TrainingError.unsupported }
            self.phase = i
            start = Double(guide.clock.frames.prefix(i).reduce(0, +)) / Double(guide.clock.fps)
            end = Double(guide.clock.frames.prefix(i + 1).reduce(0, +)) / Double(guide.clock.fps)
        } else {
            self.phase = nil
            start = 0
            end = guide.clock.duration
        }
        self.halfSpeed = halfSpeed
    }
}

/// The only boundary between the conversation and a write. Never accept a
/// network call ID as user confirmation. Every replacement has a new local ID.
@MainActor @Observable
final class CoachReview {
    enum Item {
        case plan(CoachPlan)
        case pair(CoachPair)
        case set(CoachSet)
        case guide(GuideClip)
        case weight(Exercise)
        case priority(CoachPriority)
        case rack([Double], WeightUnit)
        case machine(StationNote)
        case rest(UUID, String, Date, Int)
    }

    struct Proposal: Identifiable {
        let id = UUID()
        let callID: String?
        let item: Item
    }

    private enum Undo {
        case set(UUID, LoggedSet)
        case pair(CoachPair, WorkoutPlan)
        case lineup(CoachPlan)
        case priority(CoachPriority, CoachPriority?)
        case machine(StationNote, StationNote?)
    }

    let store: WorkoutStore
    let recap: Split?
    private let guide: (Exercise) -> MovementGuide?
    private let edited: (SetPosition, SetTarget)?
    private(set) var proposal: Proposal?
    private var reversal: Undo?
    var canUndo: Bool {
        if case let .set(workout, expected) = reversal {
            return store.log.active?.id == workout && store.log.active?.completed.last == expected
        }
        return reversal != nil
    }
    var notice: String?

    init(store: WorkoutStore, recap: Split? = nil, edited: (SetPosition, SetTarget)? = nil,
         guide: @escaping (Exercise) -> MovementGuide?) {
        self.store = store
        self.recap = recap
        self.edited = edited
        self.guide = guide
    }

    func displayedTarget(for position: SetPosition) -> SetTarget {
        guard let edited, edited.0 == position else { return position.target }
        return edited.1
    }

    func discard() {
        proposal = nil
        notice = nil
    }

    func cancel(_ ids: [String]) {
        if let id = proposal?.callID, ids.contains(id) { discard() }
    }

    @discardableResult
    func propose(_ command: CoachCommand, callID: String? = nil) -> GeminiLiveProtocol.Result {
        let previous = proposal?.item
        discard()
        let log = store.log
        let current = log.active?.next?.exercise ?? store.exercises.first
        do {
            let item: Item
            switch command {
            case let .reshape(request):
                item = .plan(try store.coachPlan(request))
            case let .pair(station):
                guard let session = log.active else { throw TrainingError.staleSet }
                item = .pair(try CoachPair(session: session, station: station))
            case let .draftSet(exercise, weight, unit, reps, effort):
                guard let session = log.active, let next = session.next else { throw TrainingError.staleSet }
                var prior: CoachSet?
                if case .set(let draft) = previous, draft.position == session.next { prior = draft }
                let load = weight ?? prior?.load ?? displayedTarget(for: next).load
                item = .set(try CoachSet(session: session, exercise: exercise, load: load,
                                         unit: unit, reps: reps, effort: effort ?? prior?.effort))
            case let .guide(exercise, phase, angle, half):
                guard let lift = exercise ?? current, let demo = guide(lift) else { throw TrainingError.unsupported }
                item = .guide(try GuideClip(guide: demo, phase: phase, angle: angle, halfSpeed: half))
            case let .explain(exercise):
                guard let lift = exercise ?? current else { throw TrainingError.unsupported }
                item = .weight(lift)
            case let .prioritize(exercise, split):
                let priority = CoachPriority(split: split ?? recap ?? log.active?.plan.split ?? store.split, exercise: exercise)
                guard priority.isValid, log.preferences[exercise] != .excluded else { throw TrainingError.unsupported }
                item = .priority(priority)
            case let .rack(labels, unit):
                guard let gym = log.gym, log.active == nil else { throw TrainingError.active }
                item = .rack(labels, unit ?? gym.unit)
            case let .setup(exercise, station, seat, grip):
                guard let gym = log.gym, gym.supports(exercise), log.temporaryGymReturnID == nil
                else { throw TrainingError.unsupported }
                let note = StationNote(gymID: gym.id, exercise: exercise, station: station, seat: seat, grip: grip)
                guard note.isValid else { throw TrainingError.unsupported }
                item = .machine(note)
            case let .rest(seconds):
                guard let session = log.active, let token = session.currentRestToken,
                      let end = session.restUntil, end > store.coachDate, [-15, 0, 15].contains(seconds)
                else { throw TrainingError.staleSet }
                item = .rest(session.id, token, end, seconds)
            case .discard: return .discarded
            }
            proposal = Proposal(callID: callID, item: item)
            return .review
        } catch {
            switch command {
            case .pair: notice = "No compatible pair of unstarted lifts here. Check Plan for other moves."
            case .guide: notice = "That view or phase isn’t available for this exercise. Try a full rep."
            case .reshape: notice = "Can’t fit that request. Check pins, equipment, saved routines and available time."
            case .rest: notice = "There’s no active rest to adjust."
            default: notice = error.localizedDescription
            }
            return .unavailable
        }
    }

    /// Only local controls can supply edits. The original workout, position,
    /// gym and timer are checked again inside the transaction.
    @discardableResult
    func confirm(_ id: UUID, set: CoachSet? = nil, machine: StationNote? = nil, travel: TravelDraft? = nil) -> Bool {
        guard let proposal, proposal.id == id else { return false }
        do {
            let result: String
            let undo: Undo?
            switch proposal.item {
            case let .plan(plan):
                try store.applyCoachPlan(plan)
                result = "Today’s plan is ready. Review weights before starting."
                undo = .lineup(plan)
            case let .pair(pair):
                guard store.save({ try pair.apply(to: &$0) }), let applied = store.log.active?.plan else { return false }
                result = "Paired for this workout. Undo before starting the pair."
                undo = .pair(pair, applied)
            case let .set(original):
                let value = set ?? original
                guard original.position == value.position, original.gym == value.gym else { throw TrainingError.staleSet }
                let now = store.coachDate
                guard store.save({ try value.record(in: &$0, at: now) }),
                      let last = store.log.active?.completed.last else { return false }
                result = "Logged \(value.reps) reps of \(value.position.exercise.title)."
                undo = .set(value.position.workout, last)
            case let .priority(priority):
                let prior = store.log.coachPriority
                guard store.savePriority(priority) else { throw TrainingError.unsupported }
                result = "Saved for the next eligible \(priority.split.shortTitle) workout."
                undo = .priority(priority, prior)
            case let .machine(original):
                let value = machine ?? original
                guard value.gymID == original.gymID, value.exercise == original.exercise else { throw TrainingError.invalidGym }
                let old = store.log.stationNotes?.first { $0.id == value.id }
                guard store.save({ try $0.saveStation(value) }) else { return false }
                result = "Setup saved at this gym."
                undo = .machine(value, old)
            case let .rest(workout, token, until, seconds):
                guard let active = store.log.active, active.id == workout, active.currentRestToken == token,
                      active.restUntil == until, until > store.coachDate else { throw TrainingError.staleSet }
                guard seconds == 0 ? store.skipRest() : store.adjustRest(by: seconds) else { return false }
                result = store.log.active?.restUntil == nil ? "Rest ended." : "Rest adjusted."
                undo = nil
            case .rack:
                guard let travel, try store.startTravel(travel) else { return false }
                result = "Travel workout started."
                undo = nil
            case .guide, .weight: return false
            }
            self.proposal = nil
            notice = result
            reversal = undo
            return true
        } catch {
            notice = error.localizedDescription
            return false
        }
    }

    func undo() {
        guard let reversal else { return }
        let ok: Bool
        switch reversal {
        case .set:
            ok = canUndo && store.save { try $0.undo() }
        case let .pair(pair, applied):
            ok = store.save { try pair.undo(in: &$0, applied: applied) }
        case let .lineup(plan):
            ok = store.log.active == nil && store.exercises == plan.exercises
                && store.minutes == plan.request.minutes && store.lineupChangeLabel != nil
            if ok { store.undoLineupChange() }
        case let .priority(priority, previous):
            ok = store.log.coachPriority == priority && store.savePriority(previous)
        case let .machine(value, previous):
            ok = store.log.stationNotes?.contains(value) == true && store.save {
                $0.deleteStation(value.id)
                if let previous { try $0.saveStation(previous) }
            }
        }
        self.reversal = nil
        self.proposal = nil
        notice = ok ? "Undone." : "The workout has changed. Check it before editing."
    }
}

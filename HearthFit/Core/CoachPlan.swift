import Foundation

struct CoachPlanRequest: Equatable {
    let minutes: Int
    var keep: [Exercise] = []
    var focus: Muscle?
    var unavailable: Set<Equipment> = []
}

struct CoachPlan: Equatable {
    let request: CoachPlanRequest
    let gym: Gym
    let split: Split
    let original: [Exercise]
    let pins: Set<Exercise>
    let originalMinutes: Int
    let lifts: [PlannedLift]
    var exercises: [Exercise] { lifts.map(\.exercise) }
    var timing: WorkoutTiming { WorkoutTiming(lifts: lifts, minutes: request.minutes) }
}

struct TravelDraft {
    let home: UUID
    let planner: Planner
    let exercises: [Exercise]
    var weights: [Exercise: Double]

    func plan(using log: TrainingLog) throws -> WorkoutPlan {
        guard log.active == nil, home == log.selectedGymID else { throw TrainingError.invalidGym }
        return try planner.makePlan(exercises: exercises, loads: weights, schemes: log.loadingSchemes ?? [:],
                                    history: log.history, goal: log.effectiveGoal)
    }
}

extension WorkoutStore {
    /// Restrict the *planning copy* of the gym. Actual inventory, saved
    /// routines and future time preferences never change when using this.
    func coachPlan(_ request: CoachPlanRequest) throws -> CoachPlan {
        guard let gym = log.gym, log.active == nil, !isReplay, activeRoutineName == nil,
              draftSupersets.isEmpty, [20, 30, 45, 60].contains(request.minutes)
        else { throw TrainingError.unsupported }
        var available = gym
        available.equipment.subtract(request.unavailable)
        let planner = log.planner(for: available, split: split, minutes: request.minutes,
                                  at: coachDate, including: recoveryActivities)
        let candidates = Set(planner.candidates)
        var slots = Dictionary(uniqueKeysWithValues: exercises.enumerated().compactMap { i, lift in
            held.contains(lift) ? (i, lift) : nil
        })
        var required = held.union(request.keep)
        guard required.isSubset(of: candidates) else { throw TrainingError.unsupported }
        if let focus = request.focus, !required.contains(where: { $0.muscle == focus }) {
            let options = exercises + planner.exercises() + planner.candidates
            guard let choice = options.first(where: { candidates.contains($0) && $0.muscle == focus })
            else { throw TrainingError.unsupported }
            required.insert(choice)
        }
        // Preserve pin indices and the order of explicitly requested lifts.
        for lift in request.keep + Exercise.allCases where required.contains(lift) && !slots.values.contains(lift) {
            guard let i = (0..<11).first(where: { slots[$0] == nil }) else { throw TrainingError.unsupported }
            slots[i] = lift
        }
        var lineup = planner.exercises(keeping: slots)
        guard required.isSubset(of: lineup), slots.allSatisfy({ i, lift in
            lineup.indices.contains(i) && lineup[i] == lift
        }) else { throw TrainingError.unsupported }
        let lastPin = slots.keys.max() ?? -1
        let timestamp = coachDate
        func estimate(_ lineup: [Exercise]) throws -> CoachPlan {
            let lifts = try lineup.map { exercise in
                // A placeholder for time estimation never becomes a confirmed weight.
                let estimate = proposedLoad(for: exercise) ?? log.suggestion(
                    for: exercise, in: gym, light: split == .light, at: timestamp
                )?.load ?? gym.range(for: exercise).map { $0.load(at: $0.lastIndex) }
                return try PlannedLift.build(
                    exercise, in: gym, topLoad: estimate, light: split == .light,
                    scheme: log.loadingScheme(for: exercise), history: log.history, goal: log.effectiveGoal,
                    heroWarmup: Planner.usesDumbbellHeroWarmup(exercise, in: lineup, split: split)
                )
            }
            return CoachPlan(request: request, gym: gym, split: split, original: exercises, pins: held,
                             originalMinutes: minutes, lifts: lifts)
        }
        // The general planner reserves a full minute per warm-up before
        // weights are known. Use the actual ramp and rest schedule here to
        // retain an existing accessory when the tighter budget allows it.
        let limit = WorkoutTiming.capacity(minutes: request.minutes, heavy: 0, light: split == .light)
        while !lineup.isEmpty {
            var plan = try estimate(lineup)
            if plan.timing.seconds <= request.minutes * 60 {
                for extra in exercises where candidates.contains(extra) && !extra.heavy && !lineup.contains(extra) {
                    guard lineup.count < limit else { break }
                    let expanded = try estimate(lineup + [extra])
                    if expanded.timing.seconds <= request.minutes * 60 {
                        plan = expanded
                        lineup.append(extra)
                    }
                }
                return plan
            }
            guard lineup.count - 1 > lastPin else { break }
            lineup.removeLast()
        }
        throw TrainingError.emptyPlan
    }

    func travelDraft(_ rack: TravelRack) throws -> TravelDraft {
        guard let home = log.gym?.id, log.active == nil, !isReplay, activeRoutineName == nil,
              draftSupersets.isEmpty else { throw TrainingError.unsupported }
        let gym = try rack.gym()
        let planner = log.planner(for: gym, split: split, minutes: minutes, at: coachDate, including: recoveryActivities)
        let supported = Set(planner.candidates)
        guard held.isSubset(of: supported) else { throw TrainingError.unsupported }
        let kept = supported.intersection(exercises)
        var chosen: [Exercise] = []
        for lift in exercises {
            if kept.contains(lift) {
                chosen.append(lift)
            } else if let swap = planner.replacements(for: lift, in: chosen + Array(kept)).first {
                chosen.append(swap)
            }
        }
        guard !chosen.isEmpty else { throw TrainingError.emptyPlan }
        var weights: [Exercise: Double] = [:]
        for lift in chosen where gym.range(for: lift) != nil {
            weights[lift] = log.suggestion(for: lift, in: gym, light: split == .light, at: coachDate)?.load
        }
        return TravelDraft(home: home, planner: planner, exercises: chosen, weights: weights)
    }
}

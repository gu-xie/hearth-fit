import Foundation

struct Planner {
    let gym: Gym
    let split: Split
    let minutes: Int
    let preferences: [Exercise: Preference]
    let recovery: [Muscle: Int]
    var variability: GenerationVariability = .balanced
    var recentCounts: [Exercise: Int] = [:]

    var candidates: [Exercise] {
        Exercise.allCases.filter { lift in
            gym.supports(lift) && (split.groups.contains(lift.muscle.group) || lift.isCore)
                && preferences[lift] != .excluded && !(split == .light && lift.heavy)
        }
    }

    func replacements(for exercise: Exercise, in draft: [Exercise]) -> [Exercise] {
        if exercise.isCore {
            return candidates.filter { $0.isCore && !draft.contains($0) }
                .sorted { rank($0, replacing: exercise) < rank($1, replacing: exercise) }
        }
        return candidates.filter { !$0.isCore && $0.muscle.group == exercise.muscle.group && !draft.contains($0) }
            .sorted { rank($0, replacing: exercise) < rank($1, replacing: exercise) }
    }

    /// A missing load calls for a weight-free alternative. A dip or pull-up
    /// still requires lifting the whole body, so leave those to the manual picker.
    func weightReviewReplacement(for exercise: Exercise, in draft: [Exercise]) -> Exercise? {
        replacements(for: exercise, in: draft).first { lift in
            lift.gear.isEmpty || lift.gear == [.resistanceBand]
        }
    }

    /// A stable sort preserves catalog order for equally suitable movements.
    private func rank(_ lift: Exercise, replacing other: Exercise? = nil) -> Int {
        let preference = (preferences[lift] ?? .neutral).rank
        let pattern = other.map { $0.muscle == lift.muscle ? 0 : 1 } ?? 0
        // With otherwise equal choices, put the equipment the lifter
        // selected to use. Bodyweight movements still fill missing patterns.
        let noEquipment = lift.gear.isEmpty ? 1 : 0
        let recencyAdjustment: Int
        switch variability {
        case .balanced:
            recencyAdjustment = 0
        case .low:
            recencyAdjustment = recentCounts[lift, default: 0] > 0 ? -150 : 0
        case .high:
            recencyAdjustment = min(3, recentCounts[lift, default: 0]) * 150
        }
        return preference * 1000 + pattern * 200 + recencyAdjustment + (100 - (recovery[lift.muscle] ?? 100)) + noEquipment
    }

    func exercises(variation: Int = 0, keeping requested: [Int: Exercise] = [:]) -> [Exercise] {
        func capacity(_ heavy: Int) -> Int {
            WorkoutTiming.capacity(minutes: minutes, heavy: heavy, light: split == .light)
        }
        var pool = candidates
        let size = min(capacity(0), pool.count)
        // Reserve the exact slot before ranking. A reroll must not use a held
        // lift twice, or bring it back after an exclusion or equipment change.
        var fixed: [Int: Exercise] = [:]
        for index in 0..<size {
            if let lift = requested[index], let i = pool.firstIndex(of: lift) {
                fixed[index] = pool.remove(at: i)
            }
        }
        var mainPool = pool.filter { !$0.isCore }
        var corePool = pool.filter(\.isCore)
        if !mainPool.isEmpty {
            let start = max(variation, 0) % mainPool.count
            mainPool = Array(mainPool[start...] + mainPool[..<start])
        }
        if !corePool.isEmpty {
            let start = max(variation, 0) % corePool.count
            corePool = Array(corePool[start...] + corePool[..<start])
        }
        let hasFixedCore = fixed.values.contains(where: \.isCore)
        var result: [Exercise] = []
        var bars = fixed.values.filter(\.heavy).count
        let reserved = (fixed.keys.max() ?? -1) + 1
        while result.count < min(size, max(reserved, capacity(bars))) {
            let currentLimit = min(size, max(reserved, capacity(bars)))
            let minLimitForCore = split == .light ? 2 : max(2, split.groups.count + 1)
            let hasCoreAlready = hasFixedCore || result.contains(where: \.isCore)
            let wantsEndCore = !hasCoreAlready && !corePool.isEmpty && currentLimit >= minLimitForCore && fixed[currentLimit - 1] == nil
            func corePriority(_ lift: Exercise) -> Int {
                (preferences[lift] ?? .neutral).rank * 1000
                    + min(3, recentCounts[lift, default: 0]) * 200
                    + (100 - (recovery[lift.muscle] ?? 100))
            }
            if let lift = fixed[result.count] {
                result.append(lift)
                continue
            }
            if wantsEndCore && result.count == currentLimit - 1 {
                guard let pick = corePool.min(by: { corePriority($0) < corePriority($1) }) else { break }
                result.append(pick)
                corePool.removeAll { $0 == pick }
                continue
            }
            let groups = split.groups
            let desired = groups[result.count % groups.count]
            let nextLimit = min(size, max(reserved, capacity(bars + 1)))
            let reserveCoreOnNext = !hasCoreAlready && !corePool.isEmpty && nextLimit >= minLimitForCore && fixed[nextLimit - 1] == nil
            let minAfterRamp = result.count + 1 + (reserveCoreOnNext ? 1 : 0)
            let canFitRamp = capacity(bars + 1) >= max(minAfterRamp, reserved, groups.count)
                && (bars + 1) * WorkoutTiming.rampSeconds <= minutes * 60
            let fittingMain = canFitRamp ? mainPool : mainPool.filter { !$0.heavy }
            if !fittingMain.isEmpty {
                let matching = fittingMain.filter { split == .fresh || $0.muscle.group == desired }
                let available = matching.isEmpty ? fittingMain : matching
                func priority(_ lift: Exercise) -> Int {
                    let repetitions = result.filter { $0.muscle == lift.muscle }.count
                    let extraHeavy = lift.heavy && bars > 0
                    let repeatPattern = result.contains { $0.movement == lift.movement }
                    return rank(lift) + min(repetitions, 3) * 110
                        + (repeatPattern ? 150 : 0) + (extraHeavy ? 1_500 : 0)
                }
                guard let pick = available.min(by: { priority($0) < priority($1) }) else { break }
                result.append(pick)
                if pick.heavy { bars += 1 }
                mainPool.removeAll { $0 == pick }
            } else if !hasCoreAlready, let pick = corePool.min(by: { corePriority($0) < corePriority($1) }) {
                result.append(pick)
                corePool.removeAll { $0 == pick }
                break
            } else {
                break
            }
        }
        return result
    }

    func makePlan(
        exercises: [Exercise],
        loads: [Exercise: Double],
        schemes: [Exercise: LoadingScheme] = [:],
        history: [TrainingSession] = [],
        goal: TrainingGoal = .balanced
    ) throws -> WorkoutPlan {
        guard gym.isValid else { throw TrainingError.invalidGym }
        guard !exercises.isEmpty else { throw TrainingError.emptyPlan }
        let permitted = Set(candidates)
        guard Set(exercises).count == exercises.count, Set(exercises).isSubset(of: permitted) else {
            throw TrainingError.unsupported
        }
        let lifts = try exercises.map {
            try PlannedLift.build(
                $0, in: gym, topLoad: loads[$0], light: split == .light,
                scheme: schemes[$0], history: history, goal: goal
            )
        }
        return WorkoutPlan(gym: gym, split: split, minutes: minutes, lifts: lifts)
    }
}

import Foundation

enum TrainingGoal: String, Codable, CaseIterable, Identifiable {
    case balanced
    case strength
    case hypertrophy

    var id: Self { self }

    var label: String {
        switch self {
        case .balanced: "Balanced"
        case .strength: "Strength"
        case .hypertrophy: "Hypertrophy"
        }
    }

    var summary: String {
        switch self {
        case .balanced:
            "Mix strength ramps on heavy barbell lifts with straight working sets"
        case .strength:
            "Prioritize heavier top sets and lower reps across compound lifts"
        case .hypertrophy:
            "Use double progression to add reps inside your range before adding weight"
        }
    }
}

enum ExerciseTier: String, Codable, CaseIterable, Identifiable {
    case heavyCompound = "Heavy compound"
    case secondaryCompound = "Secondary compound"
    case isolation = "Isolation"

    var id: Self { self }
}

extension Exercise {
    var tier: ExerciseTier {
        switch self {
        case .benchPress, .overheadPress, .barbellRow, .backSquat, .deadlift:
            .heavyCompound
        case .floorPress, .shoulderPress, .pushUp, .pikePushUp, .closeGripPushUp,
             .plankUpDown, .kneePushUp, .wallPushUp, .chestDip, .tricepsDip, .machineChestPress,
             .dumbbellRow, .pullUp, .floorRow, .latPulldown, .seatedRow,
             .gobletSquat, .dumbbellHinge, .dumbbellBridge, .squat, .lunge,
             .gluteBridge, .lateralLunge, .singleLegHinge, .kettlebellSquat,
             .kettlebellDeadlift, .legPress:
            .secondaryCompound
        case .tricepsExtension, .lateralRaise, .chestFly, .tricepsKickback,
             .scapularPushUp, .wallTricepsExtension, .cablePushdown,
             .curl, .reverseFly, .hammerCurl, .shrug, .pullover, .pronePull,
             .reverseSnowAngel, .proneT, .selfResistedCurl, .swimmer, .birdDog,
             .proneY, .bandPullApart, .bandCurl, .cableCurl,
             .weightedCalfRaise, .calfRaise, .hamstringWalkout, .donkeyKick,
             .legExtension, .legCurl:
            .isolation
        }
    }

    var defaultScheme: LoadingScheme {
        defaultScheme(for: .balanced)
    }

    func defaultScheme(for goal: TrainingGoal) -> LoadingScheme {
        if isCore { return goal == .hypertrophy ? .doubleProgression : .straight }
        return switch (goal, tier) {
        case (.balanced, .heavyCompound): .rampPyramid
        case (.balanced, .secondaryCompound), (.balanced, .isolation): .straight
        case (.strength, .heavyCompound): .rampPyramid
        case (.strength, .secondaryCompound): .topSetBackOff
        case (.strength, .isolation): .straight
        case (.hypertrophy, _): .doubleProgression
        }
    }
}

enum LoadingScheme: String, Codable, CaseIterable, Identifiable {
    case straight
    case rampPyramid
    case topSetBackOff
    case doubleProgression

    var id: Self { self }

    var label: String {
        switch self {
        case .straight: "Straight sets"
        case .rampPyramid: "Ramp / pyramid"
        case .topSetBackOff: "Top set + back-off"
        case .doubleProgression: "Double progression"
        }
    }

    var summary: String {
        switch self {
        case .straight: "Same weight and reps across working sets"
        case .rampPyramid: "Build up to your heaviest set with fewer reps"
        case .topSetBackOff: "One heavy set followed by lighter volume sets"
        case .doubleProgression: "Add reps inside your range before adding weight"
        }
    }
}

enum LoadingSchemeBuilder {
    static func repRange(for exercise: Exercise) -> ClosedRange<Int> {
        if exercise.isCore { return 15...25 }
        return switch exercise.tier {
        case .heavyCompound: 5...8
        case .secondaryCompound: 8...12
        case .isolation: 10...15
        }
    }

    static func straightReps(for exercise: Exercise, goal: TrainingGoal = .balanced) -> Int {
        if exercise.isCore { return goal == .strength ? 15 : 20 }
        return switch (goal, exercise.tier) {
        case (.balanced, .heavyCompound): 5
        case (.balanced, .secondaryCompound), (.balanced, .isolation): 10
        case (.strength, .heavyCompound): 5
        case (.strength, .secondaryCompound): 6
        case (.strength, .isolation): 8
        case (.hypertrophy, .heavyCompound): 8
        case (.hypertrophy, .secondaryCompound): 10
        case (.hypertrophy, .isolation): 12
        }
    }

    static func heaviestSetTargetReps(
        for exercise: Exercise,
        scheme: LoadingScheme,
        goal: TrainingGoal,
        light: Bool
    ) -> Int {
        if light { return exercise.isCore ? 12 : 6 }
        switch scheme {
        case .straight:
            return straightReps(for: exercise, goal: goal)
        case .rampPyramid:
            if exercise.isCore { return 15 }
            return exercise.tier == .heavyCompound ? 3 : 6
        case .topSetBackOff:
            if exercise.isCore { return 15 }
            switch exercise.tier {
            case .heavyCompound: return 5
            case .secondaryCompound: return 6
            case .isolation: return 8
            }
        case .doubleProgression:
            return repRange(for: exercise).lowerBound
        }
    }

    static func workingSets(
        for exercise: Exercise,
        topLoad: Double,
        in range: LoadRange?,
        scheme: LoadingScheme,
        light: Bool,
        history: [TrainingSession],
        before: Date? = nil,
        unit: WeightUnit? = nil,
        goal: TrainingGoal = .balanced
    ) -> [SetTarget] {
        if light {
            let load = range.map { $0.load(at: $0.index(atOrBelow: topLoad)) } ?? topLoad
            let reps = exercise.isCore ? 12 : 6
            return Array(repeating: SetTarget(load: load, reps: reps, isWarmup: false), count: 2)
        }

        guard let range else {
            let effectiveRepRange = repRange(for: exercise)
            let targetLoad: Double
            let step = (unit ?? .lb) == .lb ? 2.5 : 1.25
            if exercise.allowsAddedWeight, topLoad > 0 {
                let maxLoad = (unit ?? .lb) == .lb ? 200.0 : 100.0
                targetLoad = min(maxLoad, ((topLoad + 1e-7) / step).rounded(.down) * step)
            } else {
                targetLoad = 0
            }
            switch scheme {
            case .doubleProgression:
                let reps = nextDoubleProgressionReps(
                    for: exercise,
                    topLoad: targetLoad,
                    repRange: effectiveRepRange,
                    history: history,
                    unit: unit
                )
                return Array(repeating: SetTarget(load: targetLoad, reps: reps, isWarmup: false), count: 3)
            case .rampPyramid:
                if exercise.allowsAddedWeight, targetLoad > 0 {
                    let mid = max(0, targetLoad - step)
                    let low = max(0, targetLoad - step * 2)
                    return zip([low, mid, targetLoad], exercise.isCore ? [22, 18, 15] : [10, 8, 6]).map {
                        SetTarget(load: $0, reps: $1, isWarmup: false)
                    }
                }
                return (exercise.isCore ? [22, 18, 15] : [12, 10, 8]).map { SetTarget(load: targetLoad, reps: $0, isWarmup: false) }
            case .topSetBackOff:
                let topReps = exercise.isCore ? 15 : (exercise.tier == .isolation ? 8 : 6)
                let backOffReps = exercise.isCore ? 20 : topReps + 2
                if exercise.allowsAddedWeight, targetLoad > 0 {
                    let rawBackOff = ((targetLoad * 0.85 + 1e-7) / step).rounded(.down) * step
                    let backOff = min(max(0, targetLoad - step), rawBackOff)
                    return [
                        SetTarget(load: targetLoad, reps: topReps, isWarmup: false),
                        SetTarget(load: backOff, reps: backOffReps, isWarmup: false),
                        SetTarget(load: backOff, reps: backOffReps, isWarmup: false)
                    ]
                }
                return [topReps, backOffReps, backOffReps].map {
                    SetTarget(load: targetLoad, reps: $0, isWarmup: false)
                }
            case .straight:
                let reps = carriedStraightReps(for: exercise, history: history, before: before) ?? straightReps(for: exercise, goal: goal)
                return Array(repeating: SetTarget(load: targetLoad, reps: reps, isWarmup: false), count: 3)
            }
        }

        let end = range.index(atOrBelow: topLoad)
        let top = range.load(at: end)

        switch scheme {
        case .straight:
            let reps = carriedStraightReps(for: exercise, history: history, before: before) ?? straightReps(for: exercise, goal: goal)
            return Array(repeating: SetTarget(load: top, reps: reps, isWarmup: false), count: 3)

        case .rampPyramid:
            if exercise.tier == .heavyCompound {
                let first = end - min(2, max(0, end - 3))
                return (0...2).map { offset in
                    SetTarget(load: range.load(at: min(end, first + offset)), reps: 5 - offset, isWarmup: false)
                }
            }
            let indices: [Int]
            if end >= 2 {
                indices = [end - 2, end - 1, end]
            } else if end == 1 {
                indices = [0, 1, 1]
            } else {
                indices = [0, 0, 0]
            }
            return zip(indices, [10, 8, 6]).map { idx, reps in
                SetTarget(load: range.load(at: idx), reps: reps, isWarmup: false)
            }

        case .topSetBackOff:
            let topReps: Int
            let backOffReps: Int
            switch exercise.tier {
            case .heavyCompound:
                topReps = 5
                backOffReps = 8
            case .secondaryCompound:
                topReps = 6
                backOffReps = 8
            case .isolation:
                topReps = 8
                backOffReps = 10
            }
            let backOffIndex = end == 0
                ? 0
                : min(end - 1, range.index(atOrBelow: top * 0.85))
            let backOffLoad = range.load(at: backOffIndex)
            return [
                SetTarget(load: top, reps: topReps, isWarmup: false),
                SetTarget(load: backOffLoad, reps: backOffReps, isWarmup: false),
                SetTarget(load: backOffLoad, reps: backOffReps, isWarmup: false)
            ]

        case .doubleProgression:
            let reps = nextDoubleProgressionReps(
                for: exercise,
                topLoad: top,
                repRange: repRange(for: exercise),
                history: history,
                unit: unit
            )
            return Array(repeating: SetTarget(load: top, reps: reps, isWarmup: false), count: 3)
        }
    }

    static func warmups(
        for exercise: Exercise,
        firstWorkingLoad: Double,
        in range: LoadRange
    ) -> [SetTarget] {
        guard exercise.tier == .heavyCompound else { return [] }
        let first = range.index(atOrBelow: firstWorkingLoad)
        let work = range.load(at: first)
        let warmupCount = min(4, first)
        let reps = [10, 6, 4, 2]
        let ratios = [0.0, 0.40, 0.60, 0.80]
        var previous = -1
        var sets: [SetTarget] = []
        for index in 0..<warmupCount {
            let proposed = range.index(atOrBelow: work * ratios[index])
            let next = min(max(proposed, previous + 1), first - (warmupCount - index))
            sets.append(SetTarget(load: range.load(at: next), reps: reps[index], isWarmup: true))
            previous = next
        }
        if first == 0 {
            sets.append(SetTarget(load: work, reps: 6, isWarmup: true))
        }
        return sets
    }

    static func carriedStraightReps(
        for exercise: Exercise,
        history: [TrainingSession],
        before date: Date? = nil
    ) -> Int? {
        var streakReps: Int?
        for session in history where session.plan.split != .light {
            let logged = session.completed.filter { $0.exercise == exercise && !$0.actual.isWarmup }
            guard !logged.isEmpty,
                  let lift = session.plan.lifts.first(where: { $0.exercise == exercise }) else { continue }
            guard let heaviestIndex = logged.indices.max(by: {
                let lhs = logged[$0].actual, rhs = logged[$1].actual
                return lhs.load == rhs.load ? lhs.reps < rhs.reps : lhs.load < rhs.load
            }) else { continue }
            let heaviest = logged[heaviestIndex]
            if let date, heaviest.loggedAt > date { continue }
            if exercise.isCore && heaviest.actual.load > 1e-7 {
                // Legacy weighted Core sets must not override new high-rep bodyweight Core prescriptions.
                return nil
            }
            let prevTargets = lift.sets.filter { !$0.isWarmup }
            guard let firstTarget = prevTargets.first,
                  prevTargets.allSatisfy({ $0.reps == firstTarget.reps }) else { return nil }
            let prescribed = prevTargets.indices.contains(heaviestIndex) ? prevTargets[heaviestIndex] : firstTarget
            let actual = heaviest.actual
            let wasMissedAtSameOrLowerLoad = actual.reps < prescribed.reps && actual.load <= prescribed.load + 1e-7
            if let target = streakReps {
                if actual.reps == target {
                    if actual.reps != prescribed.reps && !wasMissedAtSameOrLowerLoad {
                        return target
                    }
                    if prescribed.reps == target {
                        continue
                    } else {
                        return nil
                    }
                } else if wasMissedAtSameOrLowerLoad && prescribed.reps == target {
                    continue
                } else {
                    return nil
                }
            } else {
                if wasMissedAtSameOrLowerLoad {
                    streakReps = prescribed.reps
                    continue
                }
                if actual.reps != prescribed.reps {
                    return actual.reps
                } else {
                    streakReps = actual.reps
                }
            }
        }
        return nil
    }

    private static func nextDoubleProgressionReps(
        for exercise: Exercise,
        topLoad: Double,
        repRange: ClosedRange<Int>,
        history: [TrainingSession],
        unit: WeightUnit?
    ) -> Int {
        for session in history where session.plan.split != .light {
            guard let lift = session.plan.lifts.first(where: { $0.exercise == exercise }) else { continue }
            let logged = session.completed.filter { $0.exercise == exercise && !$0.actual.isWarmup }
            guard !logged.isEmpty else { continue }
            let tolerance: Double = (unit != nil && session.plan.gym.unit != unit) ? 0.5 : 0.01
            let allMatchLoad = logged.allSatisfy { entry in
                let converted = unit.map { session.plan.gym.unit.convert(entry.actual.load, to: $0) } ?? entry.actual.load
                return abs(converted - topLoad) < tolerance
            }
            guard allMatchLoad else { return repRange.lowerBound }
            let prevTargets = lift.sets.filter { !$0.isWarmup }
            let prevTargetReps = prevTargets.first?.reps ?? repRange.lowerBound
            let achievedFloor = logged.map(\.actual.reps).min() ?? prevTargetReps
            let raisedLoad = !prevTargets.isEmpty && zip(logged, prevTargets).allSatisfy { $0.actual.load > $1.load + 1e-7 }
            if raisedLoad {
                let clampedAchieved = min(max(achievedFloor, repRange.lowerBound), repRange.upperBound)
                if logged.count >= prevTargets.count && achievedFloor >= repRange.lowerBound {
                    return min(repRange.upperBound, clampedAchieved + 1)
                }
                return clampedAchieved
            }
            let effectiveBase = min(max(max(prevTargetReps, achievedFloor), repRange.lowerBound), repRange.upperBound)
            if logged.count >= prevTargets.count && logged.allSatisfy({ $0.actual.reps >= prevTargetReps }) {
                return min(repRange.upperBound, effectiveBase + 1)
            }
            return effectiveBase
        }
        return repRange.lowerBound
    }
}

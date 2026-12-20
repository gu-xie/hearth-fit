import Foundation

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
             .plankUpDown, .kneePushUp, .wallPushUp, .machineChestPress,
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
        tier == .heavyCompound ? .rampPyramid : .straight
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
        switch exercise.tier {
        case .heavyCompound: 5...8
        case .secondaryCompound: 8...12
        case .isolation: 10...15
        }
    }

    static func workingSets(
        for exercise: Exercise,
        topLoad: Double,
        in range: LoadRange?,
        scheme: LoadingScheme,
        light: Bool,
        history: [TrainingSession],
        unit: WeightUnit? = nil
    ) -> [SetTarget] {
        if light {
            let load = range.map { $0.load(at: $0.index(atOrBelow: topLoad)) } ?? topLoad
            return Array(repeating: SetTarget(load: load, reps: 6, isWarmup: false), count: 2)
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
                    return zip([low, mid, targetLoad], [10, 8, 6]).map {
                        SetTarget(load: $0, reps: $1, isWarmup: false)
                    }
                }
                return [12, 10, 8].map { SetTarget(load: targetLoad, reps: $0, isWarmup: false) }
            case .topSetBackOff:
                let topReps = exercise.tier == .isolation ? 8 : 6
                let backOffReps = topReps + 2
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
                return Array(repeating: SetTarget(load: targetLoad, reps: 10, isWarmup: false), count: 3)
            }
        }

        let end = range.index(atOrBelow: topLoad)
        let top = range.load(at: end)

        switch scheme {
        case .straight:
            let reps = exercise.tier == .heavyCompound ? 5 : 10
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
            let clamped = min(max(prevTargetReps, repRange.lowerBound), repRange.upperBound)
            if logged.count >= prevTargets.count && logged.allSatisfy({ $0.actual.reps >= prevTargetReps }) {
                return min(repRange.upperBound, clamped + 1)
            }
            return clamped
        }
        return repRange.lowerBound
    }
}

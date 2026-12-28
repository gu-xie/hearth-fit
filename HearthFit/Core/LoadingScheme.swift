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
        case .benchPress, .overheadPress, .barbellRow, .backSquat, .deadlift,
             .closeGripBenchPress, .frontSquat, .barbellRDL, .barbellHipThrust:
            .heavyCompound
        case .floorPress, .shoulderPress, .pushUp, .pikePushUp, .closeGripPushUp,
             .plankUpDown, .kneePushUp, .wallPushUp, .chestDip, .tricepsDip, .machineChestPress,
             .dumbbellRow, .pullUp, .floorRow, .latPulldown, .seatedRow,
             .gobletSquat, .dumbbellHinge, .dumbbellBridge, .squat, .lunge,
             .gluteBridge, .lateralLunge, .singleLegHinge, .kettlebellSquat,
             .kettlebellDeadlift, .legPress,
             .vUp, .plankShoulderTap, .mountainClimber, .hangingKneeRaise,
             .dumbbellBenchPress, .arnoldPress, .uprightRow,
             .chinUp, .singleArmRow, .rearDeltRow,
             .bulgarianSplitSquat, .dumbbellLunge, .dumbbellSingleLegRDL,
             .kettlebellSwing, .kettlebellPress, .kettlebellRow, .bandChestPress, .bandSquat:
            .secondaryCompound
        case .tricepsExtension, .lateralRaise, .chestFly, .tricepsKickback,
             .scapularPushUp, .wallTricepsExtension, .cablePushdown,
             .curl, .reverseFly, .hammerCurl, .shrug, .pullover, .pronePull,
             .reverseSnowAngel, .proneT, .selfResistedCurl, .swimmer, .birdDog,
             .proneY, .bandPullApart, .bandCurl, .cableCurl,
             .weightedCalfRaise, .calfRaise, .hamstringWalkout, .donkeyKick,
             .legExtension, .legCurl,
             .crunch, .bicycleCrunch, .deadBug, .lyingLegRaise, .russianTwist,
             .sidePlankDip, .bandPallofPress,
             .floorFly, .skullCrusher, .frontRaise,
             .superman, .concentrationCurl, .reverseCurl, .crossBodyCurl,
             .seatedCalfRaise, .facePull, .cableLateralRaise, .legPressCalfRaise:
            .isolation
        }
    }

    var defaultScheme: LoadingScheme {
        defaultScheme(for: .balanced)
    }

    func defaultScheme(for goal: TrainingGoal) -> LoadingScheme {
        if isCore { return goal == .hypertrophy ? .doubleProgression : .straight }
        if gear.contains(.dumbbells) {
            return goal == .hypertrophy ? .doubleProgression : .straight
        }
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
        goal: TrainingGoal = .balanced,
        plates: [Double]? = nil,
        pairs: [Double: Int]? = nil,
        strictPlates: Bool = false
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
                let effectiveUnit = unit ?? .lb
                let effectivePlates = BarbellPlateMath.normalizedPlates(plates ?? Gym.defaultBarPlates(effectiveUnit))
                let solver = BarbellPlateMath.Solver(barWeight: range.minimum, plates: effectivePlates, maxTotal: top, pairs: pairs)
                let indices = heavyRampWorkingIndices(
                    end: end,
                    top: top,
                    in: range,
                    plates: effectivePlates,
                    solver: solver,
                    strictPlates: strictPlates
                )
                return zip(indices, [5, 4, 3]).map { idx, reps in
                    SetTarget(load: range.load(at: idx), reps: reps, isWarmup: false)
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
            let backOffLoad: Double
            if exercise.tier == .heavyCompound {
                let effectiveUnit = unit ?? .lb
                let effectivePlates = BarbellPlateMath.normalizedPlates(plates ?? Gym.defaultBarPlates(effectiveUnit))
                let solver = BarbellPlateMath.Solver(barWeight: range.minimum, plates: effectivePlates, maxTotal: top, pairs: pairs)
                backOffLoad = heavyBackOffLoad(
                    end: end,
                    top: top,
                    in: range,
                    plates: effectivePlates,
                    unit: effectiveUnit,
                    solver: solver,
                    strictPlates: strictPlates
                )
            } else {
                let backOffIndex = end == 0
                    ? 0
                    : min(end - 1, range.index(atOrBelow: top * 0.85))
                backOffLoad = range.load(at: backOffIndex)
            }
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

    static func heavyBackOffLoad(
        end: Int,
        top: Double,
        in range: LoadRange,
        plates: [Double],
        unit: WeightUnit,
        pairs: [Double: Int]? = nil,
        strictPlates: Bool = false
    ) -> Double {
        guard end >= 1 else { return range.load(at: 0) }
        let solver = BarbellPlateMath.Solver(barWeight: range.minimum, plates: plates, maxTotal: top, pairs: pairs)
        return heavyBackOffLoad(
            end: end,
            top: top,
            in: range,
            plates: plates,
            unit: unit,
            solver: solver,
            strictPlates: strictPlates
        )
    }

    private static func heavyBackOffLoad(
        end: Int,
        top: Double,
        in range: LoadRange,
        plates: [Double],
        unit: WeightUnit,
        solver: BarbellPlateMath.Solver,
        strictPlates: Bool
    ) -> Double {
        guard end >= 1 else { return range.load(at: 0) }
        let target = top * 0.85
        let poolIndices: [Int]
        if strictPlates && !plates.isEmpty {
            poolIndices = (0..<end).filter { solver.canBuild(range.load(at: $0)) }
            guard !poolIndices.isEmpty else { return range.load(at: end) }
        } else {
            poolIndices = Array(0..<end)
        }
        let baseline = poolIndices.last { range.load(at: $0) <= target + 1e-7 } ?? poolIndices[0]
        guard !plates.isEmpty else { return range.load(at: baseline) }
        let smallestPlate = plates.last ?? (unit == .kg ? 1.25 : 2.5)
        let microThreshold = unit == .kg ? 1.25 : 2.5
        let window = max(smallestPlate * 2.0, top * 0.05)

        var candidates: Set<Int> = [baseline]
        if let basePos = poolIndices.firstIndex(of: baseline) {
            if basePos + 1 < poolIndices.count { candidates.insert(poolIndices[basePos + 1]) }
            if basePos - 1 >= 0 { candidates.insert(poolIndices[basePos - 1]) }
        }
        for idx in poolIndices where abs(range.load(at: idx) - target) <= window + 1e-7 {
            candidates.insert(idx)
        }

        func score(_ idx: Int) -> (Int, Int, Int, Double, Int) {
            let load = range.load(at: idx)
            let dist = abs(load - target)
            let relDist = top > 0 ? dist / top : dist
            let above = load > target + 1e-7 ? 1 : 0
            if let breakdown = solver.platesPerSide(for: load) {
                let usesMicro = breakdown.contains { $0 <= microThreshold + 1e-7 } && relDist <= 0.03 + 1e-7
                let microPenalty = usesMicro ? 1 : 0
                return (0, microPenalty, breakdown.count, relDist, above)
            }
            return (1, 1, 999, relDist, above)
        }

        let best = candidates.min { score($0) < score($1) } ?? baseline
        return range.load(at: best)
    }

    private static func heavyRampWorkingIndices(
        end: Int,
        top: Double,
        in range: LoadRange,
        plates: [Double],
        solver: BarbellPlateMath.Solver,
        strictPlates: Bool
    ) -> [Int] {
        if strictPlates && !plates.isEmpty {
            let buildable = (0...end).filter { solver.canBuild(range.load(at: $0)) }
            let strictlyLower = buildable.filter { $0 < end }
            guard strictlyLower.count >= 5 else {
                if strictlyLower.count == 4 {
                    return [strictlyLower[3], end, end]
                }
                return [end, end, end]
            }
            let allowedLower = Array(strictlyLower[3...])
            let allowedSet = Set(allowedLower)
            let pairSteps = plates.map { $0 * 2.0 }.sorted()
            let maxIdealStep = top * 0.106 + 1e-7
            let preferredSteps = pairSteps.filter { $0 <= maxIdealStep }.reversed()
            let fallbackSteps = pairSteps.filter { $0 > maxIdealStep }
            let orderedSteps = Array(preferredSteps) + Array(fallbackSteps)

            for step in orderedSteps {
                let mid = top - step
                let first = top - 2.0 * step
                if range.contains(mid), range.contains(first) {
                    let i1 = range.index(atOrBelow: mid)
                    let i0 = range.index(atOrBelow: first)
                    if allowedSet.contains(i0), allowedSet.contains(i1), i0 < i1, i1 < end {
                        return [i0, i1, end]
                    }
                }
            }

            for step in orderedSteps {
                let midTarget = top - step
                let firstTarget = top - 2.0 * step
                let tol = max(step * 0.6, 1e-6)
                let midCandidates = allowedLower.filter { abs(range.load(at: $0) - midTarget) <= tol + 1e-7 }
                var best: (indices: [Int], plates: Int, distance: Double)?
                for i1 in midCandidates {
                    let firstCandidates = allowedLower.filter { $0 < i1 && abs(range.load(at: $0) - firstTarget) <= tol + 1e-7 }
                    let mLoad = range.load(at: i1)
                    let mCount = solver.plateCount(for: mLoad) ?? 99
                    for i0 in firstCandidates {
                        let fLoad = range.load(at: i0)
                        let fCount = solver.plateCount(for: fLoad) ?? 99
                        let dist = abs(mLoad - midTarget) + abs(fLoad - firstTarget)
                        let candidate = (indices: [i0, i1, end], plates: mCount + fCount, distance: dist)
                        if let current = best {
                            if (candidate.plates, candidate.distance) < (current.plates, current.distance) {
                                best = candidate
                            }
                        } else {
                            best = candidate
                        }
                    }
                }
                if let best { return best.indices }
            }

            let count = allowedLower.count
            return [allowedLower[count - 2], allowedLower[count - 1], end]
        }

        guard end >= 5 else {
            let first = end - min(2, max(0, end - 3))
            return (0...2).map { min(end, first + $0) }
        }
        let pairSteps = plates.map { $0 * 2.0 }.sorted()
        guard !pairSteps.isEmpty else {
            return [max(3, end - 2), end - 1, end]
        }

        // 0.106 puts 95 lb -> 10 lb jump (75/85/95), 185 lb -> 10 lb jump (165/175/185),
        // 205 lb -> 20 lb jump (165/185/205), 100 kg -> 10 kg jump (80/90/100).
        let maxIdealStep = top * 0.106 + 1e-7
        let preferredSteps = pairSteps.filter { $0 <= maxIdealStep }.reversed()
        let fallbackSteps = pairSteps.filter { $0 > maxIdealStep }
        let orderedSteps = Array(preferredSteps) + Array(fallbackSteps)

        func exactMatch(for step: Double) -> [Int]? {
            let mid = top - step
            let first = top - 2.0 * step
            guard range.contains(mid), range.contains(first) else { return nil }
            let i1 = range.index(atOrBelow: mid)
            let i0 = range.index(atOrBelow: first)
            guard i0 >= 3, i0 < i1, i1 < end else { return nil }
            return [i0, i1, end]
        }

        func snappedMatch(for step: Double) -> (indices: [Int], unbuildable: Int, plates: Int, distance: Double)? {
            let midTarget = top - step
            let firstTarget = top - 2.0 * step
            let tol = max(step * 0.6, 1e-6)

            let midCandidates = (4..<end).filter { abs(range.load(at: $0) - midTarget) <= tol + 1e-7 }
            var best: (indices: [Int], unbuildable: Int, plates: Int, distance: Double)?
            for i1 in midCandidates {
                let firstCandidates = (3..<i1).filter { abs(range.load(at: $0) - firstTarget) <= tol + 1e-7 }
                let mLoad = range.load(at: i1)
                let mCount = solver.plateCount(for: mLoad)
                for i0 in firstCandidates {
                    let fLoad = range.load(at: i0)
                    let fCount = solver.plateCount(for: fLoad)
                    let unbuildable = (mCount == nil ? 1 : 0) + (fCount == nil ? 1 : 0)
                    let plateCount = (mCount ?? 99) + (fCount ?? 99)
                    let dist = abs(mLoad - midTarget) + abs(fLoad - firstTarget)
                    let candidate = (indices: [i0, i1, end], unbuildable: unbuildable, plates: plateCount, distance: dist)
                    if let current = best {
                        if (candidate.unbuildable, candidate.plates, candidate.distance)
                            < (current.unbuildable, current.plates, current.distance) {
                            best = candidate
                        }
                    } else {
                        best = candidate
                    }
                }
            }
            return best
        }

        for step in orderedSteps {
            if let exact = exactMatch(for: step) {
                let midOk = solver.canBuild(range.load(at: exact[1]))
                let firstOk = solver.canBuild(range.load(at: exact[0]))
                if midOk && firstOk { return exact }
            }
        }
        for step in orderedSteps {
            if let exact = exactMatch(for: step) {
                return exact
            }
        }
        for step in orderedSteps {
            if let snapped = snappedMatch(for: step) {
                return snapped.indices
            }
        }
        return [max(3, end - 2), end - 1, end]
    }

    static func dumbbellHeroWarmups(
        firstWorkingLoad: Double,
        in range: LoadRange
    ) -> [SetTarget] {
        let first = range.index(atOrBelow: firstWorkingLoad)
        guard first > 0 else { return [] }
        let work = range.load(at: first)
        let warmupIndex = min(first - 1, range.index(atOrBelow: work * 0.65))
        return [SetTarget(load: range.load(at: warmupIndex), reps: 8, isWarmup: true)]
    }

    static func warmups(
        for exercise: Exercise,
        firstWorkingLoad: Double,
        in range: LoadRange,
        plates: [Double]? = nil,
        unit: WeightUnit? = nil,
        pairs: [Double: Int]? = nil,
        strictPlates: Bool = false
    ) -> [SetTarget] {
        guard exercise.tier == .heavyCompound else { return [] }
        let first = range.index(atOrBelow: firstWorkingLoad)
        let work = range.load(at: first)
        let effectiveUnit = unit ?? .lb
        let effectivePlates = BarbellPlateMath.normalizedPlates(plates ?? Gym.defaultBarPlates(effectiveUnit))
        let solver = BarbellPlateMath.Solver(barWeight: range.minimum, plates: effectivePlates, maxTotal: work, pairs: pairs)
        let smallestPlate = effectivePlates.last ?? (effectiveUnit == .kg ? 1.25 : 2.5)
        let microThreshold = effectiveUnit == .kg ? 1.25 : 2.5
        let maxDist = max(smallestPlate * 2.0, work * 0.09)

        let poolIndices: [Int]
        if strictPlates && !effectivePlates.isEmpty {
            poolIndices = (0..<first).filter { solver.canBuild(range.load(at: $0)) }
        } else {
            poolIndices = Array(0..<first)
        }
        let warmupCount = min(4, poolIndices.count)
        let reps = [10, 6, 4, 2]
        let ratios = [0.0, 0.40, 0.60, 0.80]

        var previousPos = -1
        var sets: [SetTarget] = []
        for index in 0..<warmupCount {
            let loPos = previousPos + 1
            let hiPos = poolIndices.count - (warmupCount - index)
            if index == 0 {
                sets.append(SetTarget(load: range.load(at: poolIndices[loPos]), reps: reps[0], isWarmup: true))
                previousPos = loPos
                continue
            }
            let target = work * ratios[index]
            let proposedPos = poolIndices[loPos...hiPos].last { range.load(at: $0) <= target + 1e-7 }
                .flatMap { idx in poolIndices.firstIndex(of: idx) } ?? loPos
            let baselinePos = min(max(proposedPos, loPos), hiPos)

            var candidatePositions: Set<Int> = [baselinePos]
            for pos in loPos...hiPos where abs(range.load(at: poolIndices[pos]) - target) <= maxDist + 1e-7 {
                candidatePositions.insert(pos)
            }
            if !effectivePlates.isEmpty && !strictPlates {
                let anyBuildableInWindow = candidatePositions.contains {
                    solver.canBuild(range.load(at: poolIndices[$0]))
                }
                if !anyBuildableInWindow {
                    for pos in loPos...hiPos {
                        if solver.canBuild(range.load(at: poolIndices[pos])) {
                            candidatePositions.insert(pos)
                        }
                    }
                }
            }

            func score(_ pos: Int) -> (Int, Int, Int, Double, Int) {
                let load = range.load(at: poolIndices[pos])
                let dist = abs(load - target)
                let relDist = work > 0 ? dist / work : dist
                let above = load > target + 1e-7 ? 1 : 0
                if let breakdown = solver.platesPerSide(for: load) {
                    let microPenalty = breakdown.contains { $0 <= microThreshold + 1e-7 } ? 1 : 0
                    return (0, microPenalty, breakdown.count, relDist, above)
                }
                return (1, 1, 999, relDist, above)
            }

            let nextPos = effectivePlates.isEmpty ? baselinePos : (candidatePositions.min { score($0) < score($1) } ?? baselinePos)
            sets.append(SetTarget(load: range.load(at: poolIndices[nextPos]), reps: reps[index], isWarmup: true))
            previousPos = nextPos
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

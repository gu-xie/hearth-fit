import Foundation

struct SetTarget: Codable, Equatable, Hashable {
    var load: Double
    var reps: Int
    var isWarmup = false
}

struct PlannedLift: Codable, Equatable, Identifiable {
    let exercise: Exercise
    let sets: [SetTarget]
    var supersetID: UUID? = nil
    var id: Exercise { exercise }
    var warmups: Int { sets.filter(\.isWarmup).count }
    var workingSets: Int { sets.count - warmups }

    /// Warm-up sets must form a contiguous prefix before working sets.
    var hasCanonicalWarmups: Bool {
        var seenWorking = false
        for set in sets {
            if set.isWarmup {
                if seenWorking { return false }
            } else {
                seenWorking = true
            }
        }
        return true
    }

    static func build(
        _ exercise: Exercise,
        in gym: Gym,
        topLoad: Double?,
        light: Bool,
        scheme: LoadingScheme? = nil,
        history: [TrainingSession] = [],
        before: Date? = nil,
        goal: TrainingGoal = .balanced,
        heroWarmup: Bool = false
    ) throws -> Self {
        guard gym.supports(exercise), !light || !exercise.heavy else { throw TrainingError.unsupported }
        let range = gym.range(for: exercise)
        let load = (exercise.isCore && topLoad == nil) ? 0 : (topLoad ?? 0)
        guard gym.allowsLoad(load, for: exercise) else { throw TrainingError.invalidLoad }
        let effectiveScheme = scheme ?? exercise.defaultScheme(for: goal)
        let strictPlates = exercise.tier == .heavyCompound && gym.barPlates != nil
        let working = LoadingSchemeBuilder.workingSets(
            for: exercise,
            topLoad: load,
            in: range,
            scheme: effectiveScheme,
            light: light,
            history: history,
            before: before,
            unit: gym.unit,
            goal: goal,
            plates: exercise.tier == .heavyCompound ? gym.effectiveBarPlates : nil,
            pairs: gym.barPlatePairs,
            strictPlates: strictPlates
        )
        let warmups: [SetTarget]
        if exercise.tier == .heavyCompound, !light, let range, let firstWork = working.first?.load {
            warmups = LoadingSchemeBuilder.warmups(
                for: exercise,
                firstWorkingLoad: firstWork,
                in: range,
                plates: gym.effectiveBarPlates,
                unit: gym.unit,
                pairs: gym.barPlatePairs,
                strictPlates: strictPlates
            )
        } else if heroWarmup, exercise.isDumbbellHero, !light, let range, let firstWork = working.first?.load {
            warmups = LoadingSchemeBuilder.dumbbellHeroWarmups(firstWorkingLoad: firstWork, in: range)
        } else {
            warmups = []
        }
        return PlannedLift(exercise: exercise, sets: warmups + working)
    }

    /// The lifter chooses the heaviest weight. Reserve up to three distinct
    /// warm-ups before allocating the last two increments to the work ramp.
    /// With a very low cap we shorten the ramp instead of increasing the cap.
    private static func ramp(to top: Double, in range: LoadRange) -> [SetTarget] {
        let end = range.index(atOrBelow: top)
        let first = end - min(2, max(0, end - 3))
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
        // A technique set at the empty bar is the only loadable warm-up
        // when the bar itself is the lifter's chosen ceiling.
        if first == 0 {
            sets.append(SetTarget(load: work, reps: 6, isWarmup: true))
        }
        for offset in 0...2 {
            sets.append(SetTarget(load: range.load(at: min(end, first + offset)), reps: 5 - offset))
        }
        return sets
    }

    /// Inserts a single dumbbell hero warm-up derived from the first working set
    /// without altering any existing working-set loads or reps.
    static func withHeroWarmup(_ sets: [SetTarget], for exercise: Exercise, in gym: Gym) -> [SetTarget] {
        guard exercise.isDumbbellHero,
              !sets.contains(where: \.isWarmup),
              let range = gym.range(for: exercise),
              let firstWork = sets.first(where: { !$0.isWarmup })?.load
        else { return sets }
        let warmups = LoadingSchemeBuilder.dumbbellHeroWarmups(firstWorkingLoad: firstWork, in: range)
        return warmups + sets
    }

    /// Canonical set-retargeting used by RoutineAdapter, WorkoutStore, and ExerciseView.
    /// Rebuilds ascending heavy barbell ramps whenever a heavy lift's top load changes,
    /// preserves scheme patterns (e.g. top set + back-off) and added bodyweight loads,
    /// and preserves custom varied working rep counts (e.g. 12, 10, 8).
    static func retarget(
        _ sets: [SetTarget],
        for exercise: Exercise,
        to topLoad: Double,
        in gym: Gym,
        scheme: LoadingScheme? = nil,
        heroWarmup: Bool = false
    ) -> [SetTarget] {
        let working = sets.filter { !$0.isWarmup }
        let warmups = sets.filter(\.isWarmup)

        guard let range = gym.range(for: exercise) else {
            if exercise.allowsAddedWeight {
                let snapped: Double
                if topLoad <= 0 {
                    snapped = 0
                } else {
                    let step = gym.addedWeightStep
                    let clamped = min(topLoad, gym.addedWeightMaximum)
                    snapped = ((clamped / step).rounded(.down) * step * 100).rounded() / 100
                }
                let addedSchemeMatches: Bool
                switch scheme {
                case .topSetBackOff:
                    addedSchemeMatches = snapped <= 0 || working.count < 2
                        || (working[0].load > working[1].load + 1e-6
                            && working.dropFirst().allSatisfy { abs($0.load - working[1].load) < 1e-6 })
                case .rampPyramid:
                    addedSchemeMatches = snapped <= 0 || working.count < 2
                        || zip(working, working.dropFirst()).allSatisfy { $0.load < $1.load }
                default:
                    addedSchemeMatches = true
                }
                let existingTop = working.map(\.load).max() ?? 0
                if !working.isEmpty
                    && abs(existingTop - snapped) < 1e-6
                    && sets.allSatisfy({ gym.allowsLoad($0.load, for: exercise) })
                    && addedSchemeMatches {
                    return sets
                }
                let looksLikeAddedBackOff = scheme == .topSetBackOff
                    || (working.count >= 2 && working[0].load > working[1].load + 1e-6
                        && working.dropFirst().allSatisfy { abs($0.load - working[1].load) < 1e-6 })
                if snapped > 0 && looksLikeAddedBackOff {
                    let step = gym.addedWeightStep
                    let maxStep = Int((snapped / step).rounded())
                    let backOffRaw = min(max(0, maxStep - 1), Int(((snapped * 0.85) / step).rounded(.down)))
                    let backOffLoad = (Double(backOffRaw) * step * 100).rounded() / 100
                    return sets.enumerated().map { idx, set in
                        if set.isWarmup { return SetTarget(load: 0, reps: set.reps, isWarmup: true) }
                        let workIdx = sets.prefix(idx).filter { !$0.isWarmup }.count
                        return SetTarget(load: workIdx == 0 ? snapped : backOffLoad, reps: set.reps, isWarmup: false)
                    }
                }
                if let scheme, snapped > 0, scheme == .rampPyramid {
                    return LoadingSchemeBuilder.workingSets(
                        for: exercise, topLoad: snapped, in: nil,
                        scheme: scheme, light: false, history: [], unit: gym.unit
                    )
                }
                return sets.map {
                    SetTarget(load: $0.isWarmup ? 0 : snapped, reps: $0.reps, isWarmup: $0.isWarmup)
                }
            }
            return sets.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) }
        }

        let end = range.index(atOrBelow: topLoad)
        let snappedTop = range.load(at: end)

        let strictPlates = exercise.tier == .heavyCompound && gym.barPlates != nil
        let platesOK = !exercise.heavy || gym.barPlates == nil || sets.allSatisfy {
            gym.platesPerSide(for: $0.load) != nil
        }
        let schemeMatches: Bool
        switch scheme {
        case .topSetBackOff:
            schemeMatches = end == 0 || working.count < 2
                || (working[0].load > working[1].load + 1e-6
                    && working.dropFirst().allSatisfy { abs($0.load - working[1].load) < 1e-6 })
        case .rampPyramid where exercise.heavy:
            schemeMatches = end < 5 || working.count < 2
                || working.map(\.reps) != [5, 4, 3]
                || zip(working, working.dropFirst()).allSatisfy { $0.load < $1.load }
        default:
            schemeMatches = true
        }
        let existingTop = working.map(\.load).max() ?? 0
        if !working.isEmpty
            && abs(existingTop - snappedTop) < 1e-6
            && sets.allSatisfy({ range.contains($0.load) })
            && warmups.allSatisfy({ $0.load <= snappedTop })
            && platesOK
            && schemeMatches {
            return heroWarmup ? Self.withHeroWarmup(sets, for: exercise, in: gym) : sets
        }

        // Preserve top-set + back-off load drop pattern if present in saved sets or requested scheme.
        let looksLikeBackOff = scheme == .topSetBackOff
            || (working.count >= 2 && working[0].load > working[1].load + 1e-6
                && working.dropFirst().allSatisfy { abs($0.load - working[1].load) < 1e-6 })
        if looksLikeBackOff {
            let backOffLoad: Double
            if exercise.tier == .heavyCompound {
                backOffLoad = LoadingSchemeBuilder.heavyBackOffLoad(
                    end: end,
                    top: snappedTop,
                    in: range,
                    plates: gym.effectiveBarPlates,
                    unit: gym.unit,
                    pairs: gym.barPlatePairs,
                    strictPlates: strictPlates
                )
            } else {
                let backOffIndex = end == 0 ? 0 : min(end - 1, range.index(atOrBelow: snappedTop * 0.85))
                backOffLoad = range.load(at: backOffIndex)
            }
            let newWork: [SetTarget] = working.enumerated().map { idx, set in
                SetTarget(load: idx == 0 ? snappedTop : backOffLoad, reps: set.reps, isWarmup: false)
            }
            let newWarmups: [SetTarget] = exercise.heavy
                ? LoadingSchemeBuilder.warmups(
                    for: exercise,
                    firstWorkingLoad: snappedTop,
                    in: range,
                    plates: gym.effectiveBarPlates,
                    unit: gym.unit,
                    pairs: gym.barPlatePairs,
                    strictPlates: strictPlates
                )
                : scaledWarmups(warmups, for: exercise, topLoad: snappedTop, end: end, in: range)
            let combined = newWarmups + newWork
            return heroWarmup ? Self.withHeroWarmup(combined, for: exercise, in: gym) : combined
        }

        if exercise.heavy {
            let standard = LoadingSchemeBuilder.workingSets(
                for: exercise, topLoad: snappedTop, in: range,
                scheme: scheme ?? .rampPyramid, light: false, history: [], unit: gym.unit,
                plates: gym.effectiveBarPlates,
                pairs: gym.barPlatePairs,
                strictPlates: strictPlates
            )
            let rampWarmups = LoadingSchemeBuilder.warmups(
                for: exercise, firstWorkingLoad: standard.first?.load ?? snappedTop, in: range,
                plates: gym.effectiveBarPlates, unit: gym.unit,
                pairs: gym.barPlatePairs,
                strictPlates: strictPlates
            )
            if working.isEmpty || working.map(\.reps) == [5, 4, 3] {
                return rampWarmups + standard
            }
            let customWork = working.map { SetTarget(load: snappedTop, reps: $0.reps, isWarmup: false) }
            return rampWarmups + customWork
        }

        let newWarmups = scaledWarmups(warmups, for: exercise, topLoad: snappedTop, end: end, in: range)
        let newWork = working.map { SetTarget(load: snappedTop, reps: $0.reps, isWarmup: false) }
        let combined = newWarmups + newWork
        return heroWarmup ? Self.withHeroWarmup(combined, for: exercise, in: gym) : combined
    }

    private static func scaledWarmups(
        _ warmups: [SetTarget],
        for exercise: Exercise,
        topLoad: Double,
        end: Int,
        in range: LoadRange
    ) -> [SetTarget] {
        guard !warmups.isEmpty else { return [] }
        if !exercise.heavy && warmups.count == 1 {
            guard end > 0 else { return [] }
            let index = min(end - 1, range.index(atOrBelow: topLoad * 0.65))
            return [SetTarget(load: range.load(at: index), reps: warmups[0].reps, isWarmup: true)]
        }
        let ratios = [0.0, 0.40, 0.60, 0.80]
        var previous = -1
        let cap = max(0, end - 1)
        var result: [SetTarget] = []
        for (idx, set) in warmups.enumerated() {
            let ratio = idx < ratios.count ? ratios[idx] : 0.80
            let proposed = range.index(atOrBelow: topLoad * ratio)
            let bounded = min(max(proposed, previous + 1), cap)
            let clamped = min(bounded, end)
            result.append(SetTarget(load: range.load(at: clamped), reps: set.reps, isWarmup: true))
            previous = clamped
        }
        return result
    }
}

struct SetSlot: Equatable {
    let lift: Int
    let set: Int
}

struct WorkoutPlan: Codable, Equatable {
    let gym: Gym
    let split: Split
    let minutes: Int
    var lifts: [PlannedLift]
    var isReplay: Bool?
    var isCustom: Bool? = nil
    var totalSets: Int { lifts.reduce(0) { $0 + $1.sets.count } }

    /// Every non-nil supersetID must appear on an exact pair of two adjacent lifts
    /// whose warm-up sets form a contiguous prefix before working sets.
    var hasValidSupersets: Bool {
        var seen: Set<UUID> = []
        var i = 0
        while i < lifts.count {
            if let id = lifts[i].supersetID {
                guard seen.insert(id).inserted,
                      i + 1 < lifts.count,
                      lifts[i + 1].supersetID == id,
                      lifts[i].hasCanonicalWarmups,
                      lifts[i + 1].hasCanonicalWarmups
                else { return false }
                i += 2
            } else {
                i += 1
            }
        }
        return true
    }

    func orderedSetSlots() -> [SetSlot] {
        var slots: [SetSlot] = []
        var i = 0
        while i < lifts.count {
            if i + 1 < lifts.count,
               let id = lifts[i].supersetID,
               lifts[i + 1].supersetID == id {
                let firstWarmups = lifts[i].sets.indices.filter { lifts[i].sets[$0].isWarmup }
                let secondWarmups = lifts[i + 1].sets.indices.filter { lifts[i + 1].sets[$0].isWarmup }
                let firstWork = lifts[i].sets.indices.filter { !lifts[i].sets[$0].isWarmup }
                let secondWork = lifts[i + 1].sets.indices.filter { !lifts[i + 1].sets[$0].isWarmup }
                for idx in firstWarmups { slots.append(SetSlot(lift: i, set: idx)) }
                for idx in secondWarmups { slots.append(SetSlot(lift: i + 1, set: idx)) }
                let rounds = max(firstWork.count, secondWork.count)
                for round in 0..<rounds {
                    if round < firstWork.count { slots.append(SetSlot(lift: i, set: firstWork[round])) }
                    if round < secondWork.count { slots.append(SetSlot(lift: i + 1, set: secondWork[round])) }
                }
                i += 2
            } else {
                for setIndex in lifts[i].sets.indices {
                    slots.append(SetSlot(lift: i, set: setIndex))
                }
                i += 1
            }
        }
        return slots
    }

    func supersetPartner(of index: Int) -> Int? {
        guard lifts.indices.contains(index), let id = lifts[index].supersetID else { return nil }
        if index + 1 < lifts.count, lifts[index + 1].supersetID == id { return index + 1 }
        if index > 0, lifts[index - 1].supersetID == id { return index - 1 }
        return nil
    }

    func supersetRoundLabel(at position: SetPosition) -> String? {
        guard let partner = supersetPartner(of: position.lift) else { return nil }
        let lift = lifts[position.lift]
        guard lift.sets.indices.contains(position.set), !lift.sets[position.set].isWarmup else { return nil }
        let workIndices = lift.sets.indices.filter { !lift.sets[$0].isWarmup }
        guard let roundIndex = workIndices.firstIndex(of: position.set) else { return nil }
        let totalRounds = max(workIndices.count, lifts[partner].workingSets)
        return "Superset · Round \(roundIndex + 1) of \(totalRounds)"
    }
}

struct SetPosition: Equatable, Hashable {
    let workout: UUID
    let lift: Int
    let set: Int
    let exercise: Exercise
    var target: SetTarget
}

/// Keep only the fields the lifter changed. Correcting the prior set can
/// change the prescription without displacing a weight or rep choice.
struct SetAdjustment: Codable, Equatable {
    let workout: UUID
    let exercise: Exercise
    let set: Int
    let load: Double?
    let reps: Int?

    init?(position: SetPosition, target: SetTarget) {
        workout = position.workout
        exercise = position.exercise
        set = position.set
        load = position.target.load == target.load ? nil : target.load
        reps = position.target.reps == target.reps ? nil : target.reps
        if load == nil && reps == nil { return nil }
    }

    func matches(_ position: SetPosition?) -> Bool {
        // The plan contains at most one lift for each exercise.
        guard let position else { return false }
        return workout == position.workout && exercise == position.exercise && set == position.set
    }

    func target(for position: SetPosition) -> SetTarget {
        guard matches(position) else { return position.target }
        var result = position.target
        if let load { result.load = load }
        if let reps { result.reps = reps }
        return result
    }
}

extension Array where Element == PlannedLift {
    mutating func clearInvalidSupersets() {
        var seen: Set<UUID> = []
        var i = 0
        while i < count {
            if let id = self[i].supersetID {
                if seen.insert(id).inserted,
                   i + 1 < count,
                   self[i + 1].supersetID == id,
                   self[i].hasCanonicalWarmups,
                   self[i + 1].hasCanonicalWarmups {
                    i += 2
                } else {
                    for j in indices where self[j].supersetID == id {
                        self[j].supersetID = nil
                    }
                    i += 1
                }
            } else {
                i += 1
            }
        }
    }
}

struct LoggedSet: Codable, Equatable {
    var id: UUID? = nil
    let exercise: Exercise
    let actual: SetTarget
    let repsInReserve: Int?
    let loggedAt: Date
}

struct TrainingSession: Codable, Equatable, Identifiable {
    static let restAdjustmentStep = 15
    static let maximumRestDuration: TimeInterval = 15 * 60

    let id: UUID
    private(set) var plan: WorkoutPlan
    let startedAt: Date
    private(set) var completed: [LoggedSet] = []
    private(set) var preparedSet: SetAdjustment?
    private(set) var restStartedAt: Date?
    private(set) var restUntil: Date?
    private(set) var finishedAt: Date?
    var review: WorkoutReview?

    init(plan: WorkoutPlan, startedAt: Date) throws {
        guard !plan.lifts.isEmpty, plan.lifts.allSatisfy({ !$0.sets.isEmpty }), plan.hasValidSupersets else {
            throw TrainingError.emptyPlan
        }
        self.id = UUID()
        self.plan = plan
        self.startedAt = startedAt
    }

    init(
        syncedID: UUID,
        plan: WorkoutPlan,
        startedAt: Date,
        completed: [LoggedSet],
        preparedSet: SetAdjustment?,
        restStartedAt: Date?,
        restUntil: Date?,
        finishedAt: Date?,
        review: WorkoutReview?
    ) {
        self.id = syncedID
        self.plan = plan
        self.startedAt = startedAt
        self.completed = completed
        self.preparedSet = preparedSet
        self.restStartedAt = restStartedAt
        self.restUntil = restUntil
        self.finishedAt = finishedAt
        self.review = review
    }

    mutating func ensureLoggedSetIDs() {
        for index in completed.indices where completed[index].id == nil {
            completed[index].id = TrainingLogSyncMapper.deterministicFallbackSetID(
                workoutID: id,
                index: index,
                set: completed[index]
            )
        }
    }

    var workingSets: [LoggedSet] { completed.filter { !$0.actual.isWarmup } }

    /// A Core finisher can accompany any split, but can't complete a split by itself.
    var hasSplitWork: Bool { completed.contains { !$0.actual.isWarmup && !$0.exercise.isCore } }

    /// Deterministic identifier for the active rest period so stale Lock Screen
    /// or Dynamic Island button taps cannot mutate a newer rest or session.
    var currentRestToken: String? {
        guard restUntil != nil else { return nil }
        return completed.last?.id?.uuidString ?? "count-\(completed.count)"
    }

    /// Index of the first lift that has zero logged sets (and sits after all started lifts
    /// and any already-started superset partner). Mutations at `>= firstUnstartedLiftIndex`
    /// never shift completed slots or break an in-progress superset pair.
    var firstUnstartedLiftIndex: Int {
        guard !completed.isEmpty else { return 0 }
        let startedLifts = plan.orderedSetSlots().prefix(completed.count).map(\.lift)
        var first = (startedLifts.max().map { $0 + 1 }) ?? 0
        if first > 0, first < plan.lifts.count, plan.supersetPartner(of: first - 1) == first {
            first += 1
        }
        return first
    }

    func effectiveTarget(lift liftIndex: Int, set setIndex: Int) -> SetTarget {
        guard plan.lifts.indices.contains(liftIndex),
              plan.lifts[liftIndex].sets.indices.contains(setIndex)
        else { return SetTarget(load: 0, reps: 1) }
        let lift = plan.lifts[liftIndex]
        let planned = lift.sets[setIndex]
        if planned.isWarmup { return planned }
        let completedForLift = completed.filter { $0.exercise == lift.exercise }
        guard let prevIndex = (0..<min(setIndex, completedForLift.count))
            .reversed()
            .first(where: { !lift.sets[$0].isWarmup && !completedForLift[$0].actual.isWarmup })
        else {
            return planned
        }
        let prevPrescribed = lift.sets[prevIndex]
        let prevActual = completedForLift[prevIndex].actual

        let load: Double
        if abs(prevActual.load - prevPrescribed.load) < 1e-7 {
            load = planned.load
        } else if abs(planned.load - prevPrescribed.load) < 1e-7 {
            load = prevActual.load
        } else if let range = plan.gym.range(for: lift.exercise) {
            let desired = prevActual.load + (planned.load - prevPrescribed.load)
            let clamped = min(range.maximum, max(range.minimum, desired))
            load = range.load(at: range.index(atOrBelow: clamped))
        } else if lift.exercise.allowsAddedWeight {
            let step = plan.gym.addedWeightStep
            let delta = planned.load - prevPrescribed.load
            let raw = min(plan.gym.addedWeightMaximum, max(0, prevActual.load + delta))
            let snapped = ((raw / step).rounded() * step * 100).rounded() / 100
            load = min(plan.gym.addedWeightMaximum, max(0, snapped))
        } else {
            load = planned.load
        }

        let reps: Int
        if prevActual.reps == prevPrescribed.reps {
            reps = planned.reps
        } else if planned.reps == prevPrescribed.reps {
            reps = prevActual.reps
        } else {
            reps = min(999, max(1, prevActual.reps + (planned.reps - prevPrescribed.reps)))
        }
        return SetTarget(load: load, reps: reps, isWarmup: false)
    }

    private var prescribedNext: SetPosition? {
        guard finishedAt == nil else { return nil }
        let slots = plan.orderedSetSlots()
        guard completed.count < slots.count else { return nil }
        let slot = slots[completed.count]
        let lift = plan.lifts[slot.lift]
        return SetPosition(
            workout: id,
            lift: slot.lift,
            set: slot.set,
            exercise: lift.exercise,
            target: effectiveTarget(lift: slot.lift, set: slot.set)
        )
    }

    var next: SetPosition? {
        guard var position = prescribedNext else { return nil }
        if let preparedSet { position.target = preparedSet.target(for: position) }
        return position
    }

    mutating func prepareNext(_ position: SetPosition, load: Double, reps: Int) throws {
        guard position == next, let base = prescribedNext else { throw TrainingError.staleSet }
        try validateSet(for: position.exercise, load: load, reps: reps, effort: nil)
        let target = SetTarget(load: load, reps: reps, isWarmup: base.target.isWarmup)
        preparedSet = SetAdjustment(position: base, target: target)
    }

    private mutating func discardDisplacedTarget() {
        if let preparedSet, !preparedSet.matches(prescribedNext) { self.preparedSet = nil }
    }

    mutating func addLift(_ lift: PlannedLift) throws {
        guard finishedAt == nil else { throw TrainingError.staleSet }
        guard plan.gym.supports(lift.exercise),
              plan.split != .light || !lift.exercise.heavy,
              !plan.lifts.contains(where: { $0.exercise == lift.exercise })
        else { throw TrainingError.unsupported }
        guard !lift.sets.isEmpty,
              lift.sets.allSatisfy({ (1...999).contains($0.reps) && plan.gym.allowsLoad($0.load, for: lift.exercise) })
        else { throw TrainingError.invalidLoad }
        var appended = lift
        appended.supersetID = nil
        plan.lifts.append(appended)
    }

    func canSwapLift(at index: Int) -> Bool {
        finishedAt == nil
            && plan.lifts.indices.contains(index)
            && (index >= firstUnstartedLiftIndex
                || (next?.lift == index && plan.supersetPartner(of: index) == nil))
    }

    mutating func swapLift(_ original: Exercise, with replacement: PlannedLift) throws {
        guard let index = plan.lifts.firstIndex(where: { $0.exercise == original }),
              canSwapLift(at: index)
        else { throw TrainingError.staleSet }
        guard plan.gym.supports(replacement.exercise),
              plan.split != .light || !replacement.exercise.heavy,
              !plan.lifts.contains(where: { $0.exercise == replacement.exercise })
        else { throw TrainingError.unsupported }
        guard !replacement.sets.isEmpty,
              replacement.sets.allSatisfy({ (1...999).contains($0.reps) && plan.gym.allowsLoad($0.load, for: replacement.exercise) })
        else { throw TrainingError.invalidLoad }

        let old = plan.lifts[index]
        let logged = completed.filter { $0.exercise == original }.count
        if logged == 0 {
            var fresh = replacement
            if old.supersetID != nil && fresh.hasCanonicalWarmups {
                fresh.supersetID = old.supersetID
            } else {
                fresh.supersetID = nil
                if let partner = plan.supersetPartner(of: index) {
                    plan.lifts[partner].supersetID = nil
                }
            }
            plan.lifts[index] = fresh
        } else {
            let kept = PlannedLift(exercise: old.exercise, sets: Array(old.sets.prefix(logged)), supersetID: nil)
            var fresh = replacement
            fresh.supersetID = nil
            plan.lifts[index] = kept
            plan.lifts.insert(fresh, at: index + 1)
        }
        discardDisplacedTarget()
    }

    mutating func removeUpcomingLift(at index: Int) throws {
        guard finishedAt == nil else { throw TrainingError.staleSet }
        guard plan.lifts.indices.contains(index),
              index >= firstUnstartedLiftIndex,
              plan.lifts.count > 1
        else { throw TrainingError.staleSet }
        if let partner = plan.supersetPartner(of: index) {
            plan.lifts[partner].supersetID = nil
        }
        plan.lifts.remove(at: index)
        discardDisplacedTarget()
        if next == nil {
            restStartedAt = nil
            restUntil = nil
        }
    }

    mutating func moveUpcomingLift(from source: Int, to destination: Int) throws {
        guard finishedAt == nil else { throw TrainingError.staleSet }
        guard plan.lifts.indices.contains(source),
              plan.lifts.indices.contains(destination),
              source >= firstUnstartedLiftIndex,
              destination >= firstUnstartedLiftIndex,
              source != destination
        else { throw TrainingError.staleSet }
        if let partner = plan.supersetPartner(of: source) {
            plan.lifts[partner].supersetID = nil
            plan.lifts[source].supersetID = nil
        }
        let item = plan.lifts.remove(at: source)
        plan.lifts.insert(item, at: destination)
        // Clear any superset whose pair was separated by the insertion.
        clearBrokenSupersets()
        discardDisplacedTarget()
    }

    mutating func toggleSuperset(at index: Int) throws {
        guard finishedAt == nil else { throw TrainingError.staleSet }
        guard index >= firstUnstartedLiftIndex,
              index + 1 < plan.lifts.count
        else { throw TrainingError.staleSet }
        defer { discardDisplacedTarget() }
        if let id = plan.lifts[index].supersetID, plan.lifts[index + 1].supersetID == id {
            plan.lifts[index].supersetID = nil
            plan.lifts[index + 1].supersetID = nil
            return
        }
        guard plan.lifts[index].hasCanonicalWarmups, plan.lifts[index + 1].hasCanonicalWarmups else {
            throw TrainingError.staleSet
        }
        // Unpair any existing partner on either lift before forming the new pair.
        if let partner = plan.supersetPartner(of: index) {
            plan.lifts[partner].supersetID = nil
            plan.lifts[index].supersetID = nil
        }
        if let partner = plan.supersetPartner(of: index + 1) {
            plan.lifts[partner].supersetID = nil
            plan.lifts[index + 1].supersetID = nil
        }
        let pairID = UUID()
        plan.lifts[index].supersetID = pairID
        plan.lifts[index + 1].supersetID = pairID
    }

    private mutating func clearBrokenSupersets() {
        plan.lifts.clearInvalidSupersets()
    }

    private func validateSet(for exercise: Exercise, load: Double, reps: Int, effort: Int?) throws {
        guard plan.gym.allowsLoad(load, for: exercise) else { throw TrainingError.invalidLoad }
        guard (1...999).contains(reps) else { throw TrainingError.invalidReps }
        if let effort, !(0...4).contains(effort) { throw TrainingError.invalidEffort }
    }

    mutating func record(
        _ position: SetPosition, load: Double, reps: Int, effort: Int?, at date: Date
    ) throws {
        guard position == next else { throw TrainingError.staleSet }
        let current = plan.lifts[position.lift]
        try validateSet(for: current.exercise, load: load, reps: reps, effort: effort)
        let warmup = current.sets[position.set].isWarmup
        let actual = SetTarget(load: load, reps: reps, isWarmup: warmup)
        preparedSet = nil
        completed.append(LoggedSet(
            id: UUID(),
            exercise: current.exercise,
            actual: actual,
            repsInReserve: effort,
            loggedAt: date
        ))
        let seconds = plan.timing.rest(after: position.set, in: current)
        if next == nil {
            restStartedAt = nil
            restUntil = nil
        } else {
            restStartedAt = date
            restUntil = date.addingTimeInterval(TimeInterval(seconds))
        }
    }

    /// Match the full snapshot so a second editor cannot overwrite a correction
    /// to the same set. Keeping its identity and time also preserves active rest.
    mutating func correctLastSet(
        workout: UUID, expected: LoggedSet, load: Double, reps: Int, effort: Int?
    ) throws {
        guard id == workout, finishedAt == nil, let index = completed.indices.last,
              completed[index] == expected else { throw TrainingError.staleSet }
        try validateSet(for: expected.exercise, load: load, reps: reps, effort: effort)
        completed[index] = LoggedSet(
            id: expected.id,
            exercise: expected.exercise,
            actual: SetTarget(load: load, reps: reps, isWarmup: expected.actual.isWarmup),
            repsInReserve: effort,
            loggedAt: expected.loggedAt
        )
    }

    mutating func adjustRest(by deltaSeconds: Int, at date: Date = .now) {
        guard finishedAt == nil, next != nil, let currentUntil = restUntil else { return }
        // A tap can arrive after zero, including on a cold launch from the
        // Lock Screen. Expiration wins even if the UI hasn't cleared yet.
        guard currentUntil > date else {
            skipRest()
            return
        }
        if deltaSeconds == 0 { return }
        let proposed = min(
            currentUntil.addingTimeInterval(TimeInterval(deltaSeconds)),
            date.addingTimeInterval(Self.maximumRestDuration),
            startedAt.addingTimeInterval(86_400 * 30 - 1)
        )
        guard proposed > date else {
            skipRest()
            return
        }
        restUntil = proposed
        restStartedAt = min(restStartedAt ?? completed.last?.loggedAt ?? date, date)
    }

    mutating func skipRest() {
        restUntil = nil
        restStartedAt = nil
    }

    mutating func undo() throws {
        guard finishedAt == nil, !completed.isEmpty else { throw TrainingError.staleSet }
        completed.removeLast()
        preparedSet = nil
        restUntil = nil
        restStartedAt = nil
    }

    mutating func finish(at date: Date) throws {
        guard finishedAt == nil, !completed.isEmpty else { throw TrainingError.nothingLogged }
        finishedAt = max(date, startedAt)
        preparedSet = nil
        restUntil = nil
        restStartedAt = nil
    }
}

enum TrainingError: LocalizedError, Equatable {
    case unsupported, invalidLoad, invalidReps, invalidEffort, invalidGym, invalidRoutine, emptyPlan, active, staleSet
    case nothingLogged, incompatibleFile, noteTooLong

    var errorDescription: String? {
        switch self {
        case .unsupported: "This exercise is unavailable for this workout."
        case .invalidLoad: "Choose a weight available at this gym."
        case .invalidReps: "Enter between 1 and 999 reps."
        case .invalidEffort: "Choose between 0 and 4+ reps in reserve."
        case .invalidGym: "Check your gym name, weight range and increments."
        case .invalidRoutine: "Check the routine name and exercises."
        case .noteTooLong: "Keep the note to \(TrainingLog.noteLimit) characters or fewer."
        case .emptyPlan: "No exercises fit these settings. Change your split or review your preferences."
        case .active: "Finish the workout in progress first."
        case .staleSet: "The current set has changed. Check the next set."
        case .nothingLogged: "Log at least one set to save this workout."
        case .incompatibleFile: "This training log uses a different or incomplete format. Your file is unchanged."
        }
    }
}

import Foundation

enum RoutineReloadMode: String, Codable, CaseIterable, Identifiable {
    case adapt
    case updateWeights
    case exact

    var id: Self { self }

    var label: String {
        switch self {
        case .adapt: "Adapt to gym"
        case .updateWeights: "Update weights"
        case .exact: "Keep saved"
        }
    }

    var subtitle: String {
        switch self {
        case .adapt: "Swap unavailable or excluded lifts and adjust weights"
        case .updateWeights: "Keep your rep scheme and refresh weights for this gym"
        case .exact: "Keep saved exercises, reps and loads where they fit"
        }
    }
}

struct SavedRoutineLift: Codable, Equatable, Identifiable {
    var id: UUID = UUID()
    var exercise: Exercise
    var pinned: Bool = false
    var sets: [SetTarget]
    var weightUnconfirmed: Bool? = nil
    var supersetID: UUID? = nil

    var workingSets: [SetTarget] {
        sets.filter { !$0.isWarmup }
    }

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

    var topLoad: Double? {
        guard weightUnconfirmed != true,
              let heaviest = workingSets.map(\.load).max(),
              heaviest > 0 else { return nil }
        return heaviest
    }

    var isValid: Bool {
        !sets.isEmpty && !workingSets.isEmpty && sets.allSatisfy { target in
            (1...999).contains(target.reps)
                && target.load.isFinite
                && (0...2000).contains(target.load)
                && abs(target.load * 100 - (target.load * 100).rounded()) < 1e-7
        }
    }
}

struct SavedRoutine: Codable, Equatable, Identifiable {
    static let nameLimit = 60

    var id: UUID = UUID()
    var name: String
    var split: Split
    var minutes: Int
    var unit: WeightUnit
    var sourceGymName: String?
    var defaultMode: RoutineReloadMode = .adapt
    var lifts: [SavedRoutineLift]
    var updatedAt: Date = .now

    /// Draft snapshots receive new IDs and timestamps on every export.
    func hasSameLineup(as other: SavedRoutine) -> Bool {
        name == other.name && split == other.split && unit == other.unit &&
        lifts.elementsEqual(other.lifts) { lhs, rhs in
            var row = lhs
            row.id = rhs.id
            return row == rhs
        }
    }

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

    var isValid: Bool {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...Self.nameLimit).contains(trimmed.count)
            && [20, 30, 45, 60].contains(minutes)
            && !lifts.isEmpty
            && hasValidSupersets
            && Set(lifts.map(\.exercise)).count == lifts.count
            && Set(lifts.map(\.id)).count == lifts.count
        else { return false }
        let addedStep = unit == .lb ? 2.5 : 1.25
        let addedMax = unit == .lb ? 200.0 : 100.0
        return lifts.allSatisfy { lift in
            guard lift.isValid else { return false }
            if lift.exercise.gear.contains(where: \.isWeighted) {
                return true
            }
            if lift.exercise.allowsAddedWeight {
                return lift.sets.allSatisfy { target in
                    target.load == 0 || (
                        target.load.isFinite
                            && target.load >= addedStep - 1e-7
                            && target.load <= addedMax + 1e-7
                            && abs(target.load / addedStep - (target.load / addedStep).rounded()) < 1e-6
                    )
                }
            }
            // Resistance bands remain strictly reps-only.
            return lift.sets.allSatisfy { $0.load == 0 }
        }
    }

    private static func normalizeSupersets(_ lifts: inout [SavedRoutineLift]) {
        var seen: Set<UUID> = []
        var i = 0
        while i < lifts.count {
            if let id = lifts[i].supersetID {
                if seen.insert(id).inserted,
                   i + 1 < lifts.count,
                   lifts[i + 1].supersetID == id,
                   lifts[i].hasCanonicalWarmups,
                   lifts[i + 1].hasCanonicalWarmups {
                    i += 2
                } else {
                    for j in lifts.indices where lifts[j].supersetID == id {
                        lifts[j].supersetID = nil
                    }
                    i += 1
                }
            } else {
                i += 1
            }
        }
    }

    static func from(
        name: String,
        lifts: [PlannedLift],
        gym: Gym,
        split: Split,
        minutes: Int,
        pinned: Set<Exercise>,
        unconfirmedWeights: Set<Exercise> = [],
        defaultMode: RoutineReloadMode = .adapt,
        updatedAt: Date = .now
    ) -> SavedRoutine {
        let trimmed = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(nameLimit))
        var savedLifts = lifts.map { lift in
            let isUnconfirmed = gym.range(for: lift.exercise) != nil && unconfirmedWeights.contains(lift.exercise)
            let savedSets = isUnconfirmed
                ? lift.sets.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) }
                : lift.sets
            return SavedRoutineLift(
                exercise: lift.exercise,
                pinned: pinned.contains(lift.exercise),
                sets: savedSets,
                weightUnconfirmed: isUnconfirmed ? true : nil,
                supersetID: lift.supersetID
            )
        }
        normalizeSupersets(&savedLifts)
        return SavedRoutine(
            name: trimmed,
            split: split,
            minutes: minutes,
            unit: gym.unit,
            sourceGymName: gym.name,
            defaultMode: defaultMode,
            lifts: savedLifts,
            updatedAt: updatedAt
        )
    }

    static func from(
        name: String,
        session: TrainingSession,
        pinned: Set<Exercise> = [],
        defaultMode: RoutineReloadMode = .adapt,
        updatedAt: Date = .now
    ) -> SavedRoutine {
        let trimmed = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(nameLimit))
        var savedLifts = session.plan.lifts.compactMap { planned -> SavedRoutineLift? in
            let performed = session.completed
                .filter { $0.exercise == planned.exercise }
                .map(\.actual)
            guard performed.contains(where: { !$0.isWarmup }) else { return nil }
            return SavedRoutineLift(
                exercise: planned.exercise,
                pinned: pinned.contains(planned.exercise),
                sets: performed,
                supersetID: planned.supersetID
            )
        }
        normalizeSupersets(&savedLifts)
        return SavedRoutine(
            name: trimmed,
            split: session.plan.split,
            minutes: session.plan.minutes,
            unit: session.plan.gym.unit,
            sourceGymName: session.plan.gym.name,
            defaultMode: defaultMode,
            lifts: savedLifts,
            updatedAt: updatedAt
        )
    }
}

enum AdaptationChange: Equatable {
    case kept
    case keptWeightUpdated(reason: String)
    case substituted(replacement: Exercise, reason: String)
    case omitted(reason: String)

    var reason: String? {
        switch self {
        case .kept: nil
        case .keptWeightUpdated(let reason), .substituted(_, let reason), .omitted(let reason): reason
        }
    }

    var isChanged: Bool {
        switch self {
        case .kept: false
        case .keptWeightUpdated, .substituted, .omitted: true
        }
    }
}

struct AdaptedLift: Equatable, Identifiable {
    var id: UUID { original.id }
    let original: SavedRoutineLift
    let exercise: Exercise?
    let sets: [SetTarget]
    let topLoad: Double?
    let change: AdaptationChange
    let alternatives: [Exercise]
    var needsWeightReview: Bool
}

struct RoutineAdaptation: Equatable {
    let routine: SavedRoutine
    let targetGym: Gym
    let mode: RoutineReloadMode
    let lifts: [AdaptedLift]

    var plannedLifts: [PlannedLift] {
        var result: [PlannedLift] = lifts.compactMap { lift in
            guard let exercise = lift.exercise, !lift.sets.isEmpty else { return nil }
            return PlannedLift(exercise: exercise, sets: lift.sets, supersetID: lift.original.supersetID)
        }
        result.clearInvalidSupersets()
        return result
    }

    var loads: [Exercise: Double] {
        var result: [Exercise: Double] = [:]
        for lift in lifts {
            if let exercise = lift.exercise,
               let load = lift.topLoad,
               targetGym.allowsLoad(load, for: exercise) {
                result[exercise] = load
            }
        }
        return result
    }

    var keptPinned: Set<Exercise> {
        Set(lifts.compactMap { lift in
            guard lift.original.pinned, let exercise = lift.exercise else { return nil }
            return exercise
        })
    }

    var substitutedCount: Int {
        lifts.filter { if case .substituted = $0.change { return true }; return false }.count
    }

    var omittedCount: Int {
        lifts.filter { if case .omitted = $0.change { return true }; return false }.count
    }

    var weightUpdatedCount: Int {
        lifts.filter { if case .keptWeightUpdated = $0.change { return true }; return false }.count
    }

    var hasChanges: Bool {
        substitutedCount > 0 || omittedCount > 0 || weightUpdatedCount > 0
    }

    var canApply: Bool {
        !plannedLifts.isEmpty
    }

    var summary: String {
        if !canApply {
            return "No lifts from \(routine.name) fit \(targetGym.name)."
        }
        var parts: [String] = []
        if substitutedCount > 0 {
            parts.append("\(substitutedCount) swapped")
        }
        if omittedCount > 0 {
            parts.append("\(omittedCount) skipped")
        }
        if weightUpdatedCount > 0 {
            parts.append("\(weightUpdatedCount) weight\(weightUpdatedCount == 1 ? "" : "s") updated")
        }
        if parts.isEmpty {
            return "Ready as saved for \(targetGym.name)."
        }
        return parts.joined(separator: " · ")
    }
}

struct GymChange: Identifiable {
    let source: Gym
    let target: Gym
    let original: SavedRoutine
    let draft: SavedRoutine
    let recovery: [Muscle: Int]
    var id: UUID { draft.id }

    func preview(log: TrainingLog, replacements: [UUID: Exercise] = [:], weights: [Exercise: Double] = [:]) -> RoutineAdaptation {
        RoutineAdapter.adapt(
            draft, to: target, log: log, mode: .adapt, overrides: replacements,
            recovery: recovery, preservingLoads: true, weights: weights
        )
    }
}

enum RoutineAdapter {
    static func adapt(
        _ routine: SavedRoutine,
        to gym: Gym,
        log: TrainingLog,
        mode: RoutineReloadMode,
        overrides: [UUID: Exercise] = [:],
        recovery: [Muscle: Int] = [:],
        preservingLoads: Bool = false,
        weights: [Exercise: Double] = [:]
    ) -> RoutineAdaptation {
        let count = routine.lifts.count
        var resolved: [AdaptedLift?] = Array(repeating: nil, count: count)
        var used: Set<Exercise> = []

        func isEligible(_ exercise: Exercise) -> Bool {
            gym.supports(exercise)
                && log.preferences[exercise] != .excluded
                && !(routine.split == .light && exercise.heavy)
        }

        func sortedIndices(pinned: Bool) -> [Int] {
            routine.lifts.indices.filter { routine.lifts[$0].pinned == pinned }
        }

        let orderedIndices = sortedIndices(pinned: true) + sortedIndices(pinned: false)

        // Pass 1: Reserve valid explicit overrides and eligible originals (pinned first)
        // so substitutions never steal another lift's own eligible exercise.
        var pendingSubstitution: [Int] = []
        for index in orderedIndices {
            let item = routine.lifts[index]
            if let requested = overrides[item.id], requested != item.exercise,
               isEligible(requested), !used.contains(requested) {
                used.insert(requested)
                let reason = isEligible(item.exercise)
                    ? "Swapped to \(requested.title)."
                    : unavailabilityReason(for: item.exercise, in: gym, split: routine.split, log: log)
                resolved[index] = buildSubstituted(
                    original: item,
                    replacement: requested,
                    reason: reason,
                    routine: routine,
                    gym: gym,
                    log: log
                )
            } else if isEligible(item.exercise), !used.contains(item.exercise) {
                used.insert(item.exercise)
                resolved[index] = buildKept(
                    original: item,
                    routine: routine,
                    gym: gym,
                    log: log,
                    mode: preservingLoads ? .exact : mode
                )
            } else {
                pendingSubstitution.append(index)
            }
        }

        // Pass 2: Handle unavailable, excluded, or override-conflicting lifts (pinned already ordered first).
        for index in pendingSubstitution {
            let item = routine.lifts[index]
            let reason: String
            if isEligible(item.exercise) && used.contains(item.exercise) {
                reason = "\(item.exercise.title) is already selected on another slot in this routine."
            } else {
                reason = unavailabilityReason(for: item.exercise, in: gym, split: routine.split, log: log)
            }
            if mode == .adapt,
               let replacement = bestReplacement(
                   for: item.exercise,
                   in: gym,
                   split: routine.split,
                   log: log,
                   recovery: recovery,
                   excluding: used
               ) {
                used.insert(replacement)
                resolved[index] = buildSubstituted(
                    original: item,
                    replacement: replacement,
                    reason: reason,
                    routine: routine,
                    gym: gym,
                    log: log
                )
            } else {
                let omittedReason = mode == .adapt
                    ? "\(reason) No replacement fits \(gym.name)."
                    : reason
                resolved[index] = AdaptedLift(
                    original: item,
                    exercise: nil,
                    sets: [],
                    topLoad: nil,
                    change: .omitted(reason: omittedReason),
                    alternatives: [],
                    needsWeightReview: false
                )
            }
        }

        // Pass 3: Populate non-duplicate eligible alternatives for every row.
        var finalized: [AdaptedLift] = routine.lifts.indices.compactMap { index in
            guard let lift = resolved[index] else { return nil }
            let occupied = used.subtracting([lift.exercise].compactMap { $0 })
            let original = lift.original.exercise
            let candidates = Exercise.allCases
                .filter { candidate in
                    candidate != lift.exercise
                        && (original.isCore
                            ? candidate.isCore
                            : (!candidate.isCore && candidate.muscle.group == original.muscle.group))
                        && isEligible(candidate)
                        && !occupied.contains(candidate)
                }
                .sorted {
                    replacementScore($0, for: lift.original.exercise, log: log, recovery: recovery)
                        < replacementScore($1, for: lift.original.exercise, log: log, recovery: recovery)
                }
            return AdaptedLift(
                original: lift.original,
                exercise: lift.exercise,
                sets: lift.sets,
                topLoad: lift.topLoad,
                change: lift.change,
                alternatives: candidates,
                needsWeightReview: lift.needsWeightReview
            )
        }

        for index in finalized.indices {
            let lift = finalized[index]
            guard let exercise = lift.exercise, let top = weights[exercise],
                  gym.range(for: exercise)?.contains(top) == true else { continue }
            let sets = PlannedLift.retarget(
                lift.sets, for: exercise, to: top, in: gym,
                scheme: lift.original.weightUnconfirmed == true ? log.loadingScheme(for: exercise) : nil
            )
            finalized[index] = AdaptedLift(
                original: lift.original, exercise: exercise, sets: sets, topLoad: top,
                change: lift.change, alternatives: lift.alternatives, needsWeightReview: false
            )
        }

        // Ensure Slot 1 dumbbell hero warm-up applies across all reload modes
        // without altering any existing working-set loads or reps.
        let finalExercises = finalized.compactMap(\.exercise)
        if let firstIndex = finalized.firstIndex(where: { $0.exercise != nil }),
           let firstExercise = finalized[firstIndex].exercise,
           Planner.usesDumbbellHeroWarmup(firstExercise, in: finalExercises, split: routine.split),
           finalized[firstIndex].topLoad != nil {
            let first = finalized[firstIndex]
            let updatedSets = PlannedLift.withHeroWarmup(first.sets, for: firstExercise, in: gym)
            if updatedSets != first.sets {
                let updatedChange: AdaptationChange = first.change == .kept
                    ? .keptWeightUpdated(reason: "Added a warm-up set for the first dumbbell lift.")
                    : first.change
                finalized[firstIndex] = AdaptedLift(
                    original: first.original,
                    exercise: first.exercise,
                    sets: updatedSets,
                    topLoad: first.topLoad,
                    change: updatedChange,
                    alternatives: first.alternatives,
                    needsWeightReview: first.needsWeightReview
                )
            }
        }

        return RoutineAdaptation(
            routine: routine,
            targetGym: gym,
            mode: mode,
            lifts: finalized
        )
    }

    private static func buildKept(
        original: SavedRoutineLift,
        routine: SavedRoutine,
        gym: Gym,
        log: TrainingLog,
        mode: RoutineReloadMode
    ) -> AdaptedLift {
        let exercise = original.exercise
        guard let range = gym.range(for: exercise), range.isValid else {
            // H3: Preserve & convert added weight for bodyweight / pull-up lifts; keep bands reps-only.
            if exercise.allowsAddedWeight {
                return buildAddedWeightKept(
                    original: original,
                    routine: routine,
                    gym: gym,
                    log: log,
                    mode: mode
                )
            }
            let sets = original.sets.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) }
            return AdaptedLift(
                original: original,
                exercise: exercise,
                sets: sets,
                topLoad: nil,
                change: .kept,
                alternatives: [],
                needsWeightReview: false
            )
        }

        let convertedSavedTop = original.topLoad.map { routine.unit.convert($0, to: gym.unit) }

        if mode == .exact {
            // H3: Unconfirmed saved weights always require review in Keep saved mode.
            if original.weightUnconfirmed == true {
                let sets = PlannedLift.retarget(original.sets, for: exercise, to: range.minimum, in: gym)
                return AdaptedLift(
                    original: original,
                    exercise: exercise,
                    sets: sets,
                    topLoad: nil,
                    change: .keptWeightUpdated(reason: "Weight was not confirmed when saved — review before starting."),
                    alternatives: [],
                    needsWeightReview: true
                )
            }
            guard let rawTop = original.topLoad else {
                let sets = PlannedLift.retarget(original.sets, for: exercise, to: range.minimum, in: gym)
                return AdaptedLift(
                    original: original,
                    exercise: exercise,
                    sets: sets,
                    topLoad: nil,
                    change: .kept,
                    alternatives: [],
                    needsWeightReview: true
                )
            }
            // M1: Snap each saved set independently instead of scaling all sets down.
            let independent = snapSetsIndependently(
                original.sets,
                sourceUnit: routine.unit,
                targetUnit: gym.unit,
                in: range
            )
            // H1: Any saved working set below the target gym's minimum requires review — never clamp up silently.
            if let lowLoad = independent.belowMinimumLoad {
                let reason = "Saved weight (\(lowLoad.loadLabel) \(routine.unit.rawValue)) is below \(gym.name)’s minimum (\(range.minimum.loadLabel) \(gym.unit.rawValue)) — review before starting."
                return AdaptedLift(
                    original: original,
                    exercise: exercise,
                    sets: independent.sets,
                    topLoad: nil,
                    change: .keptWeightUpdated(reason: reason),
                    alternatives: [],
                    needsWeightReview: true
                )
            }
            let snappedTop = independent.sets.filter { !$0.isWarmup }.map(\.load).max() ?? range.minimum
            let effectiveMax = range.load(at: range.lastIndex)
            let change: AdaptationChange
            if independent.cappedAtMax && routine.unit != gym.unit {
                change = .keptWeightUpdated(
                    reason: "Converted from \(rawTop.loadLabel) \(routine.unit.rawValue); sets above \(gym.name)’s maximum were capped at \(effectiveMax.loadLabel) \(gym.unit.rawValue)."
                )
            } else if independent.cappedAtMax {
                change = .keptWeightUpdated(
                    reason: "Sets above \(gym.name)’s maximum were capped at \(effectiveMax.loadLabel) \(gym.unit.rawValue)."
                )
            } else if routine.unit != gym.unit {
                change = .keptWeightUpdated(
                    reason: "Converted from \(rawTop.loadLabel) \(routine.unit.rawValue) to \(snappedTop.loadLabel) \(gym.unit.rawValue)."
                )
            } else if independent.roundedDownAny {
                change = .keptWeightUpdated(
                    reason: "Adjusted down to fit \(gym.name)’s available weights."
                )
            } else {
                change = .kept
            }
            return AdaptedLift(
                original: original,
                exercise: exercise,
                sets: independent.sets,
                topLoad: snappedTop,
                change: change,
                alternatives: [],
                needsWeightReview: false
            )
        }

        // .updateWeights and .adapt for an eligible original lift:
        // preserve varied rep counts & rebuild ascending heavy barbell ramps via PlannedLift.retarget.
        let suggestion = log.suggestion(for: exercise, in: gym, light: routine.split == .light,
                                        preserving: original.sets)
        let isHistorySuggestion: Bool = {
            if case .history = suggestion?.basis { return true }
            return false
        }()
        let historyAboveMin: Bool = {
            if case .history(let ref, _) = suggestion?.basis {
                return ref.unit.convert(ref.load, to: gym.unit) + 1e-6 >= range.minimum
            }
            return false
        }()

        let targetTop: Double?
        let needsReview: Bool
        var reason: String?

        // H3: Unconfirmed saved weights only auto-confirm when backed by real logged history.
        if original.weightUnconfirmed == true {
            if isHistorySuggestion, let suggestedLoad = suggestion?.load {
                targetTop = suggestedLoad
                needsReview = false
                reason = "Updated to \(suggestedLoad.loadLabel) \(gym.unit.rawValue) from recent training."
            } else {
                targetTop = nil
                needsReview = true
                reason = "Weight was not confirmed when saved — review before starting."
            }
        } else if let rawTop = original.topLoad, let convertedSavedTop,
                  convertedSavedTop + 1e-6 < range.minimum, !historyAboveMin {
            // H1: Saved load converts below gym minimum with no heavier logged history — never jump silently.
            targetTop = nil
            needsReview = true
            reason = "Saved weight (\(rawTop.loadLabel) \(routine.unit.rawValue)) is below \(gym.name)’s minimum (\(range.minimum.loadLabel) \(gym.unit.rawValue)) — review before starting."
        } else if let suggestedLoad = suggestion?.load {
            targetTop = suggestedLoad
            needsReview = false
            let differsFromSaved: Bool = {
                guard let convertedSavedTop else { return true }
                return abs(suggestedLoad - convertedSavedTop) > 1e-7
            }()
            if differsFromSaved {
                if isHistorySuggestion {
                    reason = "Updated to \(suggestedLoad.loadLabel) \(gym.unit.rawValue) from recent training."
                } else if let convertedSavedTop, routine.unit != gym.unit,
                          snapLoad(convertedSavedTop, in: range).load == suggestedLoad {
                    reason = "Converted to \(suggestedLoad.loadLabel) \(gym.unit.rawValue) for \(gym.name)."
                } else {
                    reason = "Updated to \(suggestedLoad.loadLabel) \(gym.unit.rawValue) for \(gym.name)."
                }
            }
        } else if suggestion != nil {
            targetTop = nil
            needsReview = true
            reason = "Below \(gym.name)’s minimum (\(range.minimum.loadLabel) \(gym.unit.rawValue)). Choose a weight."
        } else if let convertedSavedTop {
            let snapped = snapLoad(convertedSavedTop, in: range)
            if snapped.belowMinimum {
                targetTop = nil
                needsReview = true
                reason = "Below \(gym.name)’s minimum (\(range.minimum.loadLabel) \(gym.unit.rawValue)). Choose a weight."
            } else {
                targetTop = snapped.load
                needsReview = false
                if routine.unit != gym.unit || snapped.roundedDown {
                    reason = "Adjusted to \(snapped.load.loadLabel) \(gym.unit.rawValue) for \(gym.name)."
                }
            }
        } else {
            targetTop = nil
            needsReview = true
        }

        // H2: Always use canonical PlannedLift.retarget so heavy lifts rebuild ascending barbell ramps.
        let sets = PlannedLift.retarget(
            original.sets,
            for: exercise,
            to: targetTop ?? range.minimum,
            in: gym,
            scheme: original.weightUnconfirmed == true ? log.loadingScheme(for: exercise) : nil
        )
        let setsAdjusted = sets != original.sets || routine.unit != gym.unit
        let change: AdaptationChange = reason.map { .keptWeightUpdated(reason: $0) }
            ?? (setsAdjusted ? .keptWeightUpdated(reason: "Adjusted to fit \(gym.name)’s available weights.") : .kept)

        return AdaptedLift(
            original: original,
            exercise: exercise,
            sets: sets,
            topLoad: targetTop,
            change: change,
            alternatives: [],
            needsWeightReview: needsReview
        )
    }

    private static func buildAddedWeightKept(
        original: SavedRoutineLift,
        routine: SavedRoutine,
        gym: Gym,
        log: TrainingLog,
        mode: RoutineReloadMode
    ) -> AdaptedLift {
        let exercise = original.exercise
        let step = gym.addedWeightStep
        let maxLoad = gym.addedWeightMaximum
        func snapAdded(_ raw: Double) -> (load: Double, changed: Bool) {
            guard raw > 0 else { return (0, false) }
            let snapped = min(maxLoad, max(0, ((raw + 1e-7) / step).rounded(.down) * step))
            return (snapped, abs(snapped - raw) > 1e-7)
        }

        if mode == .exact {
            var adjustedAny = false
            var cappedAtMax = false
            let sets = original.sets.map { set -> SetTarget in
                guard set.load > 0 else { return SetTarget(load: 0, reps: set.reps, isWarmup: set.isWarmup) }
                let converted = routine.unit.convert(set.load, to: gym.unit)
                if converted > maxLoad + 1e-6 { cappedAtMax = true }
                let snapped = snapAdded(converted)
                if snapped.changed || routine.unit != gym.unit { adjustedAny = true }
                return SetTarget(load: snapped.load, reps: set.reps, isWarmup: set.isWarmup)
            }
            let top = sets.filter { !$0.isWarmup }.map(\.load).max()
            let nonZeroTop = top.flatMap { $0 > 0 ? $0 : nil }
            let change: AdaptationChange
            if cappedAtMax {
                change = .keptWeightUpdated(reason: "Added weight above \(gym.name)’s limit was capped at +\(maxLoad.loadLabel) \(gym.unit.rawValue).")
            } else if routine.unit != gym.unit, let rawTop = original.topLoad {
                let targetLabel = nonZeroTop.map { "+\($0.loadLabel) \(gym.unit.rawValue)" } ?? "Bodyweight"
                change = .keptWeightUpdated(reason: "Converted from +\(rawTop.loadLabel) \(routine.unit.rawValue) to \(targetLabel).")
            } else if adjustedAny {
                change = .keptWeightUpdated(reason: "Adjusted added weight to fit \(gym.name)’s \(step.loadLabel) \(gym.unit.rawValue) steps.")
            } else {
                change = .kept
            }
            return AdaptedLift(
                original: original,
                exercise: exercise,
                sets: sets,
                topLoad: nonZeroTop,
                change: change,
                alternatives: [],
                needsWeightReview: false
            )
        }

        // A reduction to zero means bodyweight, even if the saved lift used extra weight.
        let suggestion = log.suggestion(for: exercise, in: gym, light: routine.split == .light,
                                        preserving: original.sets)
        let savedTop = original.topLoad
        let convertedTop = savedTop.map { routine.unit.convert($0, to: gym.unit) }
        let targetTop: Double
        var reason: String?

        if let suggestedLoad = suggestion?.load {
            targetTop = suggestedLoad
            if abs(suggestedLoad - (convertedTop ?? 0)) > 1e-7 {
                let label = suggestedLoad > 0 ? "+\(suggestedLoad.loadLabel) \(gym.unit.rawValue)" : "bodyweight"
                reason = "Updated to \(label) from recent training."
            }
        } else if let convertedTop, convertedTop > 0 {
            let snapped = snapAdded(convertedTop)
            targetTop = snapped.load
            if routine.unit != gym.unit || snapped.changed {
                let label = targetTop > 0 ? "+\(targetTop.loadLabel) \(gym.unit.rawValue)" : "Bodyweight"
                reason = "Adjusted added weight to \(label) for \(gym.name)."
            }
        } else {
            targetTop = 0
        }

        let sets: [SetTarget]
        if targetTop > 0 {
            sets = PlannedLift.retarget(
                original.sets,
                for: exercise,
                to: targetTop,
                in: gym,
                scheme: log.loadingScheme(for: exercise)
            )
        } else {
            sets = original.sets.map { SetTarget(load: 0, reps: $0.reps, isWarmup: $0.isWarmup) }
        }
        return AdaptedLift(
            original: original,
            exercise: exercise,
            sets: sets,
            topLoad: targetTop > 0 ? targetTop : nil,
            change: reason.map { .keptWeightUpdated(reason: $0) } ?? .kept,
            alternatives: [],
            needsWeightReview: false
        )
    }

    private static func buildSubstituted(
        original: SavedRoutineLift,
        replacement: Exercise,
        reason: String,
        routine: SavedRoutine,
        gym: Gym,
        log: TrainingLog
    ) -> AdaptedLift {
        let light = routine.split == .light
        guard let range = gym.range(for: replacement), range.isValid else {
            let sets: [SetTarget]
            if !original.exercise.heavy && !light {
                sets = original.workingSets.map { SetTarget(load: 0, reps: $0.reps, isWarmup: false) }
            } else {
                sets = (try? PlannedLift.build(
                    replacement, in: gym, topLoad: nil, light: light,
                    scheme: log.loadingScheme(for: replacement), history: log.history, goal: log.effectiveGoal
                ).sets) ?? [SetTarget(load: 0, reps: light ? 6 : 10)]
            }
            return AdaptedLift(
                original: original,
                exercise: replacement,
                sets: sets,
                topLoad: nil,
                change: .substituted(replacement: replacement, reason: reason),
                alternatives: [],
                needsWeightReview: false
            )
        }

        let preserveReps = !replacement.heavy && !original.exercise.heavy && !light
        let template = preserveReps ? original.workingSets.map { SetTarget(load: 0, reps: $0.reps) } : nil
        let suggestion = log.suggestion(for: replacement, in: gym, light: light, preserving: template)
        let isHistorySuggestion: Bool = {
            if case .history = suggestion?.basis { return true }
            return false
        }()
        let confirmedTop: Double?
        let finalReason: String
        if original.weightUnconfirmed == true && !isHistorySuggestion {
            confirmedTop = nil
            finalReason = "\(reason) Weight was not confirmed when saved — review before starting."
        } else {
            confirmedTop = suggestion?.load.flatMap { range.contains($0) ? $0 : nil }
            finalReason = reason
        }
        let previewTop = confirmedTop ?? range.minimum
        let sets: [SetTarget]
        if let template {
            sets = template.map { SetTarget(load: previewTop, reps: $0.reps, isWarmup: false) }
        } else {
            sets = (try? PlannedLift.build(
                replacement, in: gym, topLoad: previewTop, light: light,
                scheme: log.loadingScheme(for: replacement), history: log.history, goal: log.effectiveGoal
            ).sets) ?? [SetTarget(load: previewTop, reps: light ? 6 : 10)]
        }

        return AdaptedLift(
            original: original,
            exercise: replacement,
            sets: sets,
            topLoad: confirmedTop,
            change: .substituted(replacement: replacement, reason: finalReason),
            alternatives: [],
            needsWeightReview: confirmedTop == nil
        )
    }

    private static func snapSetsIndependently(
        _ originalSets: [SetTarget],
        sourceUnit: WeightUnit,
        targetUnit: WeightUnit,
        in range: LoadRange
    ) -> (sets: [SetTarget], cappedAtMax: Bool, roundedDownAny: Bool, belowMinimumLoad: Double?) {
        var cappedAtMax = false
        var roundedDownAny = false
        var belowMinimumLoad: Double?
        let effectiveMax = range.load(at: range.lastIndex)

        let provisional = originalSets.map { set -> (reps: Int, isWarmup: Bool, snapped: Double) in
            guard set.load > 0 else {
                return (set.reps, set.isWarmup, range.minimum)
            }
            let converted = sourceUnit.convert(set.load, to: targetUnit)
            if converted + 1e-6 < range.minimum {
                if !set.isWarmup {
                    belowMinimumLoad = min(belowMinimumLoad ?? set.load, set.load)
                }
                return (set.reps, set.isWarmup, range.minimum)
            }
            if converted > effectiveMax + 1e-6 {
                cappedAtMax = true
                return (set.reps, set.isWarmup, effectiveMax)
            }
            let snapped = range.load(at: range.index(atOrBelow: converted))
            if snapped < converted - 1e-6 {
                roundedDownAny = true
            }
            return (set.reps, set.isWarmup, snapped)
        }

        let firstWorkingLoad = provisional.first { !$0.isWarmup }?.snapped ?? effectiveMax
        let sets = provisional.map { entry -> SetTarget in
            let load = entry.isWarmup ? min(entry.snapped, firstWorkingLoad) : entry.snapped
            return SetTarget(load: load, reps: entry.reps, isWarmup: entry.isWarmup)
        }
        return (sets, cappedAtMax, roundedDownAny, belowMinimumLoad)
    }

    private static func snapLoad(_ raw: Double, in range: LoadRange) -> (load: Double, roundedDown: Bool, belowMinimum: Bool) {
        guard raw.isFinite, raw + 1e-7 >= range.minimum else {
            return (range.minimum, false, true)
        }
        let snapped = range.load(at: range.index(atOrBelow: raw))
        return (snapped, snapped < raw - 1e-7, false)
    }

    private static func unavailabilityReason(
        for exercise: Exercise,
        in gym: Gym,
        split: Split,
        log: TrainingLog
    ) -> String {
        if log.preferences[exercise] == .excluded {
            return "\(exercise.title) is excluded in your preferences."
        }
        if split == .light && exercise.heavy {
            return "Heavy barbell lifts are skipped on a light day."
        }
        let missing = exercise.gear.subtracting(gym.equipment)
        if missing.isEmpty && gym.singleDumbbell == true && exercise.perHand {
            return "\(exercise.title) needs a pair of dumbbells. \(gym.name) has one dumbbell."
        }
        let labels = missing.map { $0.label.lowercased() }.sorted()
        let formatted: String
        switch labels.count {
        case 0: formatted = "different equipment"
        case 1: formatted = labels[0]
        case 2: formatted = "\(labels[0]) and \(labels[1])"
        default: formatted = labels.dropLast().joined(separator: ", ") + " and " + labels[labels.count - 1]
        }
        return "\(gym.name) lacks the \(formatted) needed for \(exercise.title.lowercased())."
    }

    private static func bestReplacement(
        for exercise: Exercise,
        in gym: Gym,
        split: Split,
        log: TrainingLog,
        recovery: [Muscle: Int],
        excluding used: Set<Exercise>
    ) -> Exercise? {
        Exercise.allCases
            .filter { candidate in
                candidate != exercise
                    && (exercise.isCore
                        ? candidate.isCore
                        : (!candidate.isCore && candidate.muscle.group == exercise.muscle.group))
                    && gym.supports(candidate)
                    && log.preferences[candidate] != .excluded
                    && !(split == .light && candidate.heavy)
                    && !used.contains(candidate)
            }
            .min {
                replacementScore($0, for: exercise, log: log, recovery: recovery)
                    < replacementScore($1, for: exercise, log: log, recovery: recovery)
            }
    }

    private static func replacementScore(
        _ candidate: Exercise,
        for original: Exercise,
        log: TrainingLog,
        recovery: [Muscle: Int]
    ) -> Int {
        let preference = (log.preferences[candidate] ?? .neutral).rank
        let muscleTier: Int
        if candidate.muscle == original.muscle && candidate.heavy == original.heavy {
            muscleTier = 0
        } else if candidate.muscle == original.muscle {
            muscleTier = 1
        } else {
            muscleTier = 2
        }
        let sameMovement = candidate.movement == original.movement ? 0 : 1
        let noEquipment = candidate.gear.isEmpty ? 1 : 0
        let fatigue = 100 - (recovery[candidate.muscle] ?? 100)
        return preference * 1000 + muscleTier * 200 + sameMovement * 60 + fatigue + noEquipment
    }
}

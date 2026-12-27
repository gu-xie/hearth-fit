import Foundation

struct SessionMilestone: Equatable, Identifiable {
    enum Kind: Equatable {
        case e1rmPR
        case loadPR
        case repPR
        case firstBaseline
        case unlockedProgress
        case weeklyGoalHit
        case streak
    }

    let id: String
    let kind: Kind
    let title: String
    let detail: String
    let exercise: Exercise?
    let group: TrainingGroup?
}

struct SessionLiftGrowth: Equatable, Identifiable {
    var id: Exercise { exercise }
    let exercise: Exercise
    let headline: String
    let deltaLabel: String
    let improved: Bool
}

struct GroupGoalProgress: Equatable, Identifiable {
    var id: TrainingGroup { group }
    let group: TrainingGroup
    let beforeSets: Int
    let afterSets: Int
    let goalSets: Int
    var hitThisSession: Bool { beforeSets < goalSets && afterSets >= goalSets }
    var metGoal: Bool { afterSets >= goalSets }
}

struct SessionRecap: Equatable {
    let unit: WeightUnit
    let workoutNumber: Int
    let weeklyStreak: Int
    let workingSets: Int
    let totalReps: Int
    let totalVolume: Double
    let volumeDeltaPercent: Double?
    let strengthScoreBefore: Int
    let strengthScoreAfter: Int
    let strengthScoreDelta: Int?
    let milestones: [SessionMilestone]
    let liftGrowth: [SessionLiftGrowth]
    let groupProgress: [GroupGoalProgress]
    let stimulatedMuscles: [String]
    let adaptationNote: String

    var headlineReward: String {
        let prCount = milestones.filter {
            $0.kind == .e1rmPR || $0.kind == .loadPR || $0.kind == .repPR
        }.count
        if prCount > 0 {
            return "\(prCount) Personal \(prCount == 1 ? "Record" : "Records") · Workout #\(workoutNumber)"
        }
        if milestones.contains(where: { $0.kind == .unlockedProgress }) {
            return "Weight Increase Unlocked · Workout #\(workoutNumber)"
        }
        if milestones.contains(where: { $0.kind == .weeklyGoalHit }) {
            return "Weekly Target Hit · Workout #\(workoutNumber)"
        }
        if weeklyStreak >= 2 {
            return "\(weeklyStreak)-Week Streak · Workout #\(workoutNumber)"
        }
        return "Workout #\(workoutNumber) complete"
    }

    static func build(
        for session: TrainingSession,
        in log: TrainingLog,
        at date: Date = .now,
        calendar: Calendar = .current
    ) -> SessionRecap {
        let unit = session.plan.gym.unit

        // Chronological isolation guarantees Journal recaps never see future sessions.
        // Preserve recorded log.history order (newest-first) when startedAt ties.
        let sessionIndex = log.history.firstIndex { $0.id == session.id }
        let orderedPrior = log.history.enumerated()
            .filter { offset, prior in
                guard prior.id != session.id, prior.finishedAt != nil else { return false }
                if prior.startedAt < session.startedAt { return true }
                if prior.startedAt == session.startedAt {
                    return sessionIndex.map { offset > $0 } ?? true
                }
                return false
            }
            .sorted { lhs, rhs in
                if lhs.element.startedAt != rhs.element.startedAt {
                    return lhs.element.startedAt > rhs.element.startedAt
                }
                return lhs.offset < rhs.offset
            }
        let priorHistory = orderedPrior.map(\.element)

        var evaluatedSession = session
        if evaluatedSession.finishedAt == nil, !evaluatedSession.completed.isEmpty {
            try? evaluatedSession.finish(at: max(date, evaluatedSession.startedAt))
        }

        let afterHistory: [TrainingSession]
        if evaluatedSession.finishedAt != nil {
            let evaluatedEntry = (offset: sessionIndex ?? -1, element: evaluatedSession)
            afterHistory = (orderedPrior + [evaluatedEntry])
                .sorted { lhs, rhs in
                    if lhs.element.startedAt != rhs.element.startedAt {
                        return lhs.element.startedAt > rhs.element.startedAt
                    }
                    return lhs.offset < rhs.offset
                }
                .map(\.element)
        } else {
            afterHistory = priorHistory
        }

        let workSets = evaluatedSession.workingSets
        let totalReps = workSets.reduce(0) { $0 + max(0, $1.actual.reps) }
        let totalVolume = displayVolume(for: evaluatedSession)
        let thisCanonicalVolume = canonicalVolume(for: evaluatedSession)

        let volumeDeltaPercent: Double? = {
            guard thisCanonicalVolume > 0 else { return nil }
            for prior in priorHistory where prior.plan.split == evaluatedSession.plan.split {
                let priorVol = canonicalVolume(for: prior)
                if priorVol > 0 {
                    let delta = ((thisCanonicalVolume - priorVol) / priorVol) * 100.0
                    return delta.isFinite ? delta : nil
                }
            }
            return nil
        }()

        // Preserve plan order for performed exercises, appending any fallback extras.
        let performedSet = Set(workSets.map(\.exercise))
        var orderedExercises = evaluatedSession.plan.lifts
            .map(\.exercise)
            .filter { performedSet.contains($0) }
        for logged in workSets where !orderedExercises.contains(logged.exercise) {
            orderedExercises.append(logged.exercise)
        }

        var prMilestones: [SessionMilestone] = []
        var baselineCandidates: [SessionMilestone] = []
        var growthEntries: [SessionLiftGrowth] = []

        for exercise in orderedExercises {
            let thisExerciseSets = workSets.filter { $0.exercise == exercise && $0.actual.reps >= 1 }
            guard !thisExerciseSets.isEmpty else { continue }
            let thisWeighted = thisExerciseSets.filter { $0.actual.load.isFinite && $0.actual.load > 0 }

            if !thisWeighted.isEmpty {
                let thisBestE1RM = thisWeighted
                    .map {
                        StrengthAnalytics.estimatedOneRM(
                            load: unit.convert($0.actual.load, to: .lb),
                            reps: $0.actual.reps
                        )
                    }
                    .max() ?? 0
                let thisMaxLoad = thisWeighted
                    .map { unit.convert($0.actual.load, to: .lb) }
                    .max() ?? 0

                var priorBestE1RM: Double = 0
                var priorMaxLoad: Double = 0
                var hasPriorWeighted = false
                var mostRecentPriorBestE1RM: Double?

                for prior in priorHistory {
                    let priorUnit = prior.plan.gym.unit
                    let priorWeighted = prior.workingSets.filter {
                        $0.exercise == exercise && $0.actual.load.isFinite && $0.actual.load > 0 && $0.actual.reps >= 1
                    }
                    guard !priorWeighted.isEmpty else { continue }
                    hasPriorWeighted = true
                    var sessionBestE1RM: Double = 0
                    for set in priorWeighted {
                        let canonicalLoad = priorUnit.convert(set.actual.load, to: .lb)
                        let est = StrengthAnalytics.estimatedOneRM(load: canonicalLoad, reps: set.actual.reps)
                        if canonicalLoad > priorMaxLoad { priorMaxLoad = canonicalLoad }
                        if est > sessionBestE1RM { sessionBestE1RM = est }
                        if est > priorBestE1RM { priorBestE1RM = est }
                    }
                    if mostRecentPriorBestE1RM == nil {
                        mostRecentPriorBestE1RM = sessionBestE1RM
                    }
                }

                if hasPriorWeighted {
                    if thisBestE1RM > priorBestE1RM + 1e-6 {
                        let newDisplay = WeightUnit.lb.convert(thisBestE1RM, to: unit)
                        let oldDisplay = WeightUnit.lb.convert(priorBestE1RM, to: unit)
                        let deltaDisplay = max(0, newDisplay - oldDisplay)
                        prMilestones.append(SessionMilestone(
                            id: "e1rmPR.\(exercise.rawValue)",
                            kind: .e1rmPR,
                            title: "New e1RM PR · \(exercise.title)",
                            detail: "\(formatMeasure(newDisplay)) \(unit.rawValue) e1RM (+\(formatDelta(deltaDisplay)) \(unit.rawValue))",
                            exercise: exercise,
                            group: exercise.muscle.group
                        ))
                    } else if thisMaxLoad > priorMaxLoad + 1e-6 {
                        let newDisplay = WeightUnit.lb.convert(thisMaxLoad, to: unit)
                        let oldDisplay = WeightUnit.lb.convert(priorMaxLoad, to: unit)
                        let deltaDisplay = max(0, newDisplay - oldDisplay)
                        prMilestones.append(SessionMilestone(
                            id: "loadPR.\(exercise.rawValue)",
                            kind: .loadPR,
                            title: "Heaviest load PR · \(exercise.title)",
                            detail: "\(newDisplay.loadLabel) \(unit.rawValue) (+\(formatDelta(deltaDisplay)) \(unit.rawValue))",
                            exercise: exercise,
                            group: exercise.muscle.group
                        ))
                    }

                    if let prevBest = mostRecentPriorBestE1RM,
                       prevBest > 0,
                       abs(thisBestE1RM - prevBest) > 1e-6 {
                        let prevDisplay = WeightUnit.lb.convert(prevBest, to: unit)
                        let newDisplay = WeightUnit.lb.convert(thisBestE1RM, to: unit)
                        let diffDisplay = newDisplay - prevDisplay
                        let pct = ((thisBestE1RM - prevBest) / prevBest) * 100.0
                        let sign = thisBestE1RM > prevBest ? "+" : "-"
                        growthEntries.append(SessionLiftGrowth(
                            exercise: exercise,
                            headline: "e1RM \(formatMeasure(prevDisplay)) → \(formatMeasure(newDisplay)) \(unit.rawValue)",
                            deltaLabel: "\(sign)\(formatDelta(abs(diffDisplay))) \(unit.rawValue) (\(sign)\(formatPercent(abs(pct)))%)",
                            improved: thisBestE1RM > prevBest
                        ))
                    }
                } else {
                    let displayE1RM = WeightUnit.lb.convert(thisBestE1RM, to: unit)
                    baselineCandidates.append(SessionMilestone(
                        id: "baseline.\(exercise.rawValue)",
                        kind: .firstBaseline,
                        title: "Baseline set · \(exercise.title)",
                        detail: "\(formatMeasure(displayE1RM)) \(unit.rawValue) e1RM logged",
                        exercise: exercise,
                        group: exercise.muscle.group
                    ))
                }
            } else {
                let thisMaxReps = thisExerciseSets.map(\.actual.reps).max() ?? 0
                let thisTotalReps = thisExerciseSets.reduce(0) { $0 + $1.actual.reps }

                var priorMaxReps = 0
                var hasPriorBW = false
                var mostRecentPriorTotalReps: Int?

                for prior in priorHistory {
                    let priorBW = prior.workingSets.filter {
                        $0.exercise == exercise && $0.actual.load == 0 && $0.actual.reps >= 1
                    }
                    guard !priorBW.isEmpty else { continue }
                    hasPriorBW = true
                    var sessionTotal = 0
                    for set in priorBW {
                        sessionTotal += set.actual.reps
                        if set.actual.reps > priorMaxReps {
                            priorMaxReps = set.actual.reps
                        }
                    }
                    if mostRecentPriorTotalReps == nil {
                        mostRecentPriorTotalReps = sessionTotal
                    }
                }

                if hasPriorBW && thisMaxReps > priorMaxReps {
                    let delta = thisMaxReps - priorMaxReps
                    prMilestones.append(SessionMilestone(
                        id: "repPR.\(exercise.rawValue)",
                        kind: .repPR,
                        title: "Rep PR · \(exercise.title)",
                        detail: "\(thisMaxReps) reps (+\(delta) vs best)",
                        exercise: exercise,
                        group: exercise.muscle.group
                    ))
                }

                if let prevTotal = mostRecentPriorTotalReps, thisTotalReps != prevTotal {
                    let diff = thisTotalReps - prevTotal
                    let sign = diff > 0 ? "+" : ""
                    growthEntries.append(SessionLiftGrowth(
                        exercise: exercise,
                        headline: "\(prevTotal) → \(thisTotalReps) reps",
                        deltaLabel: "\(sign)\(diff) \(abs(diff) == 1 ? "rep" : "reps")",
                        improved: diff > 0
                    ))
                }
            }
        }

        // Keep up to two baselines, preferring heavy barbell lifts first.
        let orderedBaselines = baselineCandidates
            .sorted { lhs, rhs in
                let lhsHeavy = lhs.exercise?.heavy == true
                let rhsHeavy = rhs.exercise?.heavy == true
                if lhsHeavy != rhsHeavy { return lhsHeavy }
                return false
            }
            .prefix(2)

        // Check unlocked next-session weight increases on the post-session history snapshot.
        let beforeLog = log.isolating(history: priorHistory)
        let afterLog = log.isolating(history: afterHistory)
        let evalDate = evaluatedSession.finishedAt ?? date
        var unlockedMilestones: [SessionMilestone] = []
        if evaluatedSession.finishedAt != nil {
            for exercise in orderedExercises where evaluatedSession.plan.gym.range(for: exercise) != nil {
                let hasWeighted = workSets.contains {
                    $0.exercise == exercise && $0.actual.load.isFinite && $0.actual.load > 0
                }
                guard hasWeighted,
                      let suggestion = afterLog.suggestion(
                          for: exercise,
                          in: evaluatedSession.plan.gym,
                          light: false,
                          at: evalDate
                      ),
                      suggestion.change == .progress,
                      let nextLoad = suggestion.load
                else { continue }
                unlockedMilestones.append(SessionMilestone(
                    id: "unlock.\(exercise.rawValue)",
                    kind: .unlockedProgress,
                    title: "Step up unlocked · \(exercise.title)",
                    detail: "Next session ready for \(nextLoad.loadLabel) \(unit.rawValue)",
                    exercise: exercise,
                    group: exercise.muscle.group
                ))
            }
        }

        let beforeScores = StrengthAnalytics.scores(from: priorHistory, unit: unit)
        let afterScores = StrengthAnalytics.scores(from: afterHistory, unit: unit)

        // Weekly muscle-group target progress using the week of the session.
        let weekBefore = TrainingWeek(log: beforeLog, at: evaluatedSession.startedAt, calendar: calendar)
        let weekAfter = TrainingWeek(log: afterLog, at: evaluatedSession.startedAt, calendar: calendar)
        let sessionGroups = Set(workSets.map(\.exercise.muscle.group))
        var groupProgress: [GroupGoalProgress] = []
        var goalMilestones: [SessionMilestone] = []
        for group in TrainingGroup.allCases where sessionGroups.contains(group) {
            let entry = GroupGoalProgress(
                group: group,
                beforeSets: weekBefore.totals[group, default: 0],
                afterSets: weekAfter.totals[group, default: 0],
                goalSets: log.weeklyGoal[group, default: 12]
            )
            groupProgress.append(entry)
            if entry.hitThisSession {
                goalMilestones.append(SessionMilestone(
                    id: "goal.\(group.rawValue)",
                    kind: .weeklyGoalHit,
                    title: "\(group.rawValue) weekly target hit",
                    detail: "\(entry.afterSets) of \(entry.goalSets) sets this week",
                    exercise: nil,
                    group: group
                ))
            }
        }

        // Consecutive calendar weeks ending on this session's week with at least one local session.
        let workoutNumber = priorHistory.count + 1
        let weeklyStreak = computeWeeklyStreak(
            endingAt: evaluatedSession.startedAt,
            history: afterHistory,
            calendar: calendar
        )
        var streakMilestones: [SessionMilestone] = []
        if weeklyStreak >= 2 {
            streakMilestones.append(SessionMilestone(
                id: "streak.\(weeklyStreak)",
                kind: .streak,
                title: "\(weeklyStreak)-week training streak",
                detail: "Consistent weekly sessions logged",
                exercise: nil,
                group: nil
            ))
        }

        let milestones = prMilestones
            + unlockedMilestones
            + goalMilestones
            + streakMilestones
            + Array(orderedBaselines)

        // Unique stimulated muscles, crediting core finishers explicitly as "Core".
        var stimulatedMuscles: [String] = []
        var seenMuscles: Set<String> = []
        for exercise in orderedExercises {
            let label = exercise.isCore ? "Core" : exercise.muscle.rawValue
            if seenMuscles.insert(label).inserted {
                stimulatedMuscles.append(label)
            }
        }

        let hitGroupNames = groupProgress.filter(\.hitThisSession).map { $0.group.rawValue }
        let adaptationNote = buildAdaptationNote(
            split: evaluatedSession.plan.split,
            muscles: stimulatedMuscles,
            hitGroups: hitGroupNames,
            workingSets: workSets.count
        )

        return SessionRecap(
            unit: unit,
            workoutNumber: workoutNumber,
            weeklyStreak: weeklyStreak,
            workingSets: workSets.count,
            totalReps: totalReps,
            totalVolume: totalVolume,
            volumeDeltaPercent: volumeDeltaPercent,
            strengthScoreBefore: beforeScores.overall,
            strengthScoreAfter: afterScores.overall,
            strengthScoreDelta: beforeScores.hasData ? afterScores.overall - beforeScores.overall : nil,
            milestones: milestones,
            liftGrowth: growthEntries,
            groupProgress: groupProgress,
            stimulatedMuscles: stimulatedMuscles,
            adaptationNote: adaptationNote
        )
    }

    private static func displayVolume(for session: TrainingSession) -> Double {
        var total = 0.0
        for set in session.workingSets {
            guard set.actual.load.isFinite, set.actual.load > 0, set.actual.reps >= 1 else { continue }
            let multiplier = set.exercise.perHand ? 2.0 : 1.0
            let contribution = set.actual.load * Double(set.actual.reps) * multiplier
            if contribution.isFinite { total += contribution }
        }
        return max(0, total.isFinite ? total : 0)
    }

    private static func canonicalVolume(for session: TrainingSession) -> Double {
        let sessionUnit = session.plan.gym.unit
        var total = 0.0
        for set in session.workingSets {
            guard set.actual.load.isFinite, set.actual.load > 0, set.actual.reps >= 1 else { continue }
            let canonicalLoad = sessionUnit.convert(set.actual.load, to: .lb)
            let multiplier = set.exercise.perHand ? 2.0 : 1.0
            let contribution = canonicalLoad * Double(set.actual.reps) * multiplier
            if contribution.isFinite { total += contribution }
        }
        return max(0, total.isFinite ? total : 0)
    }

    private static func computeWeeklyStreak(
        endingAt anchor: Date,
        history: [TrainingSession],
        calendar: Calendar
    ) -> Int {
        func weekStart(for date: Date) -> Date {
            calendar.dateInterval(of: .weekOfYear, for: date)?.start ?? calendar.startOfDay(for: date)
        }
        let activeWeeks = Set(history.filter { $0.finishedAt != nil }.map { weekStart(for: $0.startedAt) })
        var cursor = weekStart(for: anchor)
        guard activeWeeks.contains(cursor) else { return 0 }
        var streak = 0
        while activeWeeks.contains(cursor), streak < 10_000 {
            streak += 1
            guard let previous = calendar.date(byAdding: .weekOfYear, value: -1, to: cursor) else { break }
            let normalized = weekStart(for: previous)
            if normalized >= cursor { break }
            cursor = normalized
        }
        return streak
    }

    private static func buildAdaptationNote(
        split: Split,
        muscles: [String],
        hitGroups: [String],
        workingSets: Int
    ) -> String {
        let muscleList = formattedList(muscles)
        if split == .light {
            return "Lighter session logged across \(muscleList) to keep your routine moving."
        }
        if !hitGroups.isEmpty {
            let groupList = formattedList(hitGroups)
            return "You reached your weekly set target for \(groupList) while training \(muscleList). Hearth Fit’s recovery estimate tracks these muscles over roughly 48 hours."
        }
        return "Logged \(workingSets) working \(workingSets == 1 ? "set" : "sets") across \(muscleList). Hearth Fit uses your logged sets and optional reviews to estimate recovery over roughly 48 hours."
    }

    private static func formattedList(_ items: [String]) -> String {
        switch items.count {
        case 0: return "your trained muscles"
        case 1: return items[0]
        case 2: return "\(items[0]) and \(items[1])"
        default:
            let head = items.dropLast().joined(separator: ", ")
            return "\(head), and \(items[items.count - 1])"
        }
    }

    private static func formatMeasure(_ value: Double) -> String {
        guard value.isFinite else { return "0" }
        let clamped = max(0, value)
        if clamped > 999_999_999 {
            return ">999999999"
        }
        return clamped.formatted(.number.grouping(.never).precision(.fractionLength(0)))
    }

    private static func formatDelta(_ value: Double) -> String {
        guard value.isFinite else { return "0" }
        let clamped = max(0, value)
        if clamped > 999_999_999 {
            return ">999999999"
        }
        if clamped >= 0.95 || abs(clamped - clamped.rounded()) < 0.05 {
            return clamped.formatted(.number.grouping(.never).precision(.fractionLength(0)))
        }
        return clamped.formatted(.number.grouping(.never).precision(.fractionLength(1)))
    }

    private static func formatPercent(_ value: Double) -> String {
        guard value.isFinite else { return "0" }
        let magnitude = abs(value)
        if magnitude > 9_999.0 {
            return ">9999"
        }
        let capped = min(magnitude, 9_999.0)
        if abs(capped - capped.rounded()) < 0.05 {
            return capped.formatted(.number.grouping(.never).precision(.fractionLength(0)))
        }
        return capped.formatted(.number.grouping(.never).precision(.fractionLength(1)))
    }
}

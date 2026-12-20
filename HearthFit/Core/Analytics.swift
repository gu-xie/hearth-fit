import Foundation

enum GenerationVariability: String, Codable, CaseIterable, Identifiable {
    case low
    case balanced
    case high

    var id: Self { self }

    var label: String {
        switch self {
        case .low: "Consistent"
        case .balanced: "Balanced"
        case .high: "Varied"
        }
    }

    var summary: String {
        switch self {
        case .low: "Stick closely to your highest-ranked staples"
        case .balanced: "Keep core lifts steady with light rotation"
        case .high: "Rotate across more fitting exercise variations"
        }
    }
}

struct ManualRecoveryOverride: Codable, Equatable {
    var value: Int
    var setAt: Date

    var isValid: Bool {
        (0...100).contains(value)
            && setAt.timeIntervalSinceReferenceDate.isFinite
            && abs(setAt.timeIntervalSinceReferenceDate) < 1e11
    }

    func isActive(at date: Date) -> Bool {
        isValid && date >= setAt && date.timeIntervalSince(setAt) <= 48 * 3600
    }
}

struct StrengthTrendPoint: Equatable, Identifiable {
    let id: UUID
    let date: Date
    let oneRM: Double
}

struct LiftStrengthSummary: Equatable, Identifiable {
    var id: Exercise { exercise }
    let exercise: Exercise
    let unit: WeightUnit
    let bestOneRM: Double
    let latestOneRM: Double
    let bestSetLoad: Double
    let bestSetReps: Int
    let bestSetDate: Date
    let trendDelta: Double
    let sessionCount: Int
    let points: [StrengthTrendPoint]
}

struct StrengthScores: Equatable {
    let overall: Int
    let byGroup: [TrainingGroup: Int]
    let lifts: [LiftStrengthSummary]
    var hasData: Bool { !lifts.isEmpty }
}

enum StrengthAnalytics {
    /// Epley estimated 1RM formula with 30-rep upper clamp to keep estimates sane.
    static func estimatedOneRM(load: Double, reps: Int) -> Double {
        guard load.isFinite, load > 0, reps >= 1 else { return 0 }
        if reps == 1 { return load }
        let result = load * (1.0 + Double(min(reps, 30)) / 30.0)
        return result.isFinite ? result : 0
    }

    /// Pure, deterministic, offline personal strength analytics with zero population comparison.
    /// Only completed local working sets (`!isWarmup`, `load > 0`) contribute; imported workouts never do.
    static func scores(from history: [TrainingSession], unit: WeightUnit) -> StrengthScores {
        struct SetRecord {
            let sessionID: UUID
            let sessionDate: Date
            let canonicalLoad: Double
            let canonicalOneRM: Double
            let displayLoad: Double
            let displayOneRM: Double
            let reps: Int
            let loggedAt: Date
        }

        var byExercise: [Exercise: [SetRecord]] = [:]

        for session in history where session.finishedAt != nil {
            let sessionUnit = session.plan.gym.unit
            for logged in session.workingSets {
                guard logged.actual.load.isFinite, logged.actual.load > 0, logged.actual.reps >= 1 else {
                    continue
                }
                let canonicalLoad = sessionUnit.convert(logged.actual.load, to: .lb)
                let canonicalEst = estimatedOneRM(load: canonicalLoad, reps: logged.actual.reps)
                let displayLoad = sessionUnit.convert(logged.actual.load, to: unit)
                let displayEst = estimatedOneRM(load: displayLoad, reps: logged.actual.reps)
                guard canonicalEst.isFinite, canonicalEst > 0, displayEst.isFinite, displayEst > 0 else {
                    continue
                }
                byExercise[logged.exercise, default: []].append(
                    SetRecord(
                        sessionID: session.id,
                        sessionDate: session.startedAt,
                        canonicalLoad: canonicalLoad,
                        canonicalOneRM: canonicalEst,
                        displayLoad: displayLoad,
                        displayOneRM: displayEst,
                        reps: logged.actual.reps,
                        loggedAt: logged.loggedAt
                    )
                )
            }
        }

        var rankedSummaries: [(canonicalBest: Double, summary: LiftStrengthSummary)] = []
        var scoresByGroup: [TrainingGroup: [Int]] = [:]

        for (exercise, records) in byExercise {
            guard !records.isEmpty else { continue }

            // Best single set overall in canonical .lb (tie-break to most recent).
            let bestSet = records.max { lhs, rhs in
                if abs(lhs.canonicalOneRM - rhs.canonicalOneRM) > 1e-9 {
                    return lhs.canonicalOneRM < rhs.canonicalOneRM
                }
                return lhs.loggedAt < rhs.loggedAt
            }!

            // Chronological per-session max estimated 1RM (canonical for scoring, display for presentation).
            var sessionBest: [UUID: (date: Date, canonicalOneRM: Double, displayOneRM: Double)] = [:]
            for record in records {
                if let existing = sessionBest[record.sessionID] {
                    if record.canonicalOneRM > existing.canonicalOneRM {
                        sessionBest[record.sessionID] = (
                            date: existing.date,
                            canonicalOneRM: record.canonicalOneRM,
                            displayOneRM: record.displayOneRM
                        )
                    }
                } else {
                    sessionBest[record.sessionID] = (
                        date: record.sessionDate,
                        canonicalOneRM: record.canonicalOneRM,
                        displayOneRM: record.displayOneRM
                    )
                }
            }

            let orderedSessions = sessionBest.sorted { lhs, rhs in
                if lhs.value.date != rhs.value.date { return lhs.value.date < rhs.value.date }
                return lhs.key.uuidString < rhs.key.uuidString
            }
            let points = orderedSessions.map {
                StrengthTrendPoint(id: $0.key, date: $0.value.date, oneRM: $0.value.displayOneRM)
            }

            let canonicalBest = bestSet.canonicalOneRM
            guard canonicalBest.isFinite, canonicalBest > 0,
                  let latestSession = orderedSessions.last?.value else { continue }
            let canonicalLatest = latestSession.canonicalOneRM
            let sessionCount = orderedSessions.count
            let canonicalDelta: Double
            let relDelta: Double
            let displayDelta: Double
            if sessionCount >= 2 {
                let prevSession = orderedSessions[sessionCount - 2].value
                canonicalDelta = canonicalLatest - prevSession.canonicalOneRM
                relDelta = prevSession.canonicalOneRM > 0 ? canonicalDelta / prevSession.canonicalOneRM : 0
                displayDelta = latestSession.displayOneRM - prevSession.displayOneRM
            } else {
                canonicalDelta = 0
                relDelta = 0
                displayDelta = 0
            }

            let trendBonus: Double
            if relDelta > 1e-4 {
                trendBonus = 10.0
            } else if relDelta >= -1e-4 && sessionCount >= 2 {
                trendBonus = 5.0
            } else {
                trendBonus = 0.0
            }

            let rawScore = (70.0 * (canonicalLatest / canonicalBest))
                + Double(min(20, sessionCount * 4))
                + trendBonus
            let liftScore = rawScore.isFinite ? Int(min(100.0, max(0.0, rawScore)).rounded()) : 0
            scoresByGroup[exercise.muscle.group, default: []].append(liftScore)

            rankedSummaries.append((
                canonicalBest: canonicalBest,
                summary: LiftStrengthSummary(
                    exercise: exercise,
                    unit: unit,
                    bestOneRM: bestSet.displayOneRM,
                    latestOneRM: latestSession.displayOneRM,
                    bestSetLoad: bestSet.displayLoad,
                    bestSetReps: bestSet.reps,
                    bestSetDate: bestSet.loggedAt,
                    trendDelta: displayDelta,
                    sessionCount: sessionCount,
                    points: points
                )
            ))
        }

        let summaries = rankedSummaries.sorted { lhs, rhs in
            if abs(lhs.canonicalBest - rhs.canonicalBest) > 1e-9 { return lhs.canonicalBest > rhs.canonicalBest }
            return lhs.summary.exercise.rawValue < rhs.summary.exercise.rawValue
        }.map(\.summary)

        var groupScores: [TrainingGroup: Int] = [:]
        var trainedGroupScores: [Int] = []
        for group in TrainingGroup.allCases {
            if let values = scoresByGroup[group], !values.isEmpty {
                let mean = Int((Double(values.reduce(0, +)) / Double(values.count)).rounded())
                let clamped = min(100, max(0, mean))
                groupScores[group] = clamped
                trainedGroupScores.append(clamped)
            } else {
                groupScores[group] = 0
            }
        }

        let overall: Int
        if trainedGroupScores.isEmpty {
            overall = 0
        } else {
            let mean = Int((Double(trainedGroupScores.reduce(0, +)) / Double(trainedGroupScores.count)).rounded())
            overall = min(100, max(0, mean))
        }

        return StrengthScores(overall: overall, byGroup: groupScores, lifts: summaries)
    }
}

struct CalendarDaySummary: Equatable, Identifiable {
    let id: Date
    let dayNumber: Int
    let inMonth: Bool
    let localSessions: Int
    let importedWorkouts: Int
    let workingSets: Int
}

enum TrainingCalendar {
    /// Returns aligned weekly rows (multiple of 7, respecting `calendar.firstWeekday`)
    /// covering the month containing `month`. Imported Health workouts never inflate `workingSets`.
    static func monthGrid(
        for month: Date,
        sessions: [TrainingSession],
        imported: [HealthWorkout],
        calendar: Calendar = .current
    ) -> [CalendarDaySummary] {
        let monthComponents = calendar.dateComponents([.year, .month], from: month)
        guard let monthStart = calendar.date(from: monthComponents),
              let dayRange = calendar.range(of: .day, in: .month, for: monthStart),
              let lastDayOfMonth = calendar.date(byAdding: .day, value: dayRange.count - 1, to: monthStart) else {
            return []
        }

        let startWeekday = calendar.component(.weekday, from: monthStart)
        let leadingDays = (startWeekday - calendar.firstWeekday + 7) % 7
        guard let gridStart = calendar.date(byAdding: .day, value: -leadingDays, to: monthStart) else {
            return []
        }

        let endWeekday = calendar.component(.weekday, from: lastDayOfMonth)
        let lastWeekdayOfWeek = (calendar.firstWeekday + 6 - 1) % 7 + 1
        let trailingDays = (lastWeekdayOfWeek - endWeekday + 7) % 7
        let totalDays = leadingDays + dayRange.count + trailingDays

        var localSessionCounts: [Date: Int] = [:]
        var workingSetCounts: [Date: Int] = [:]
        for session in sessions where session.finishedAt != nil {
            let work = session.workingSets
            let sessionDay = calendar.startOfDay(for: session.startedAt)
            localSessionCounts[sessionDay, default: 0] += 1
            for set in work {
                let setDay = calendar.startOfDay(for: set.loggedAt)
                workingSetCounts[setDay, default: 0] += 1
            }
        }

        var importedCounts: [Date: Int] = [:]
        for workout in HealthWorkout.visible(imported, at: .distantFuture) {
            let day = calendar.startOfDay(for: workout.startedAt)
            importedCounts[day, default: 0] += 1
        }

        var days: [CalendarDaySummary] = []
        days.reserveCapacity(totalDays)
        for offset in 0..<totalDays {
            guard let rawDate = calendar.date(byAdding: .day, value: offset, to: gridStart) else { continue }
            let dayStart = calendar.startOfDay(for: rawDate)
            let dayNumber = calendar.component(.day, from: dayStart)
            let inMonth = calendar.isDate(dayStart, equalTo: monthStart, toGranularity: .month)
            days.append(
                CalendarDaySummary(
                    id: dayStart,
                    dayNumber: dayNumber,
                    inMonth: inMonth,
                    localSessions: localSessionCounts[dayStart, default: 0],
                    importedWorkouts: importedCounts[dayStart, default: 0],
                    workingSets: workingSetCounts[dayStart, default: 0]
                )
            )
        }
        return days
    }

    static func monthTitle(for month: Date, calendar: Calendar = .current) -> String {
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.locale = calendar.locale ?? .current
        formatter.timeZone = calendar.timeZone
        formatter.setLocalizedDateFormatFromTemplate("MMMM yyyy")
        return formatter.string(from: month)
    }
}

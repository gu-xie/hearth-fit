import Foundation

/// Single tunable configuration for Week day classification and next-day suggestion (#92).
enum WeekClassifierConfig {
    /// Minimum share of the day's §11 strain required for a pure Strength or Cardio classification.
    static let dominantShareThreshold: Double = 0.60
    /// Maximum active minutes (with no workout) for a day to classify as Rest.
    static let restMaxActiveMinutes: Double = 20.0
    /// Minimum strength §11 strain to qualify as a full Strength day (below this -> Light when active).
    static let minimumStrengthStrain: Double = 15.0
    /// Minimum cardio §11 strain to qualify as a full Cardio day (below this -> Light when active, e.g., walk-only).
    static let minimumCardioStrain: Double = 25.0
    /// Recovery threshold below which tomorrow's suggestion always recommends Rest.
    static let lowRecoveryRestThreshold: Int = 40
    /// Number of trailing calendar days inspected for the alternation pattern.
    static let patternLookbackDays: Int = 14
    /// Approximate active minutes credited per 1,000 steps when no explicit active-minutes reading exists.
    static let estimatedActiveMinutesPer1000Steps: Double = 10.0
}

enum WeekDayActivityType: String, CaseIterable, Codable, Equatable, Sendable {
    case strength
    case cardio
    case mixed
    case light
    case rest

    /// Any non-rest day counts as active (including Light days).
    var isActive: Bool { self != .rest }

    var label: String {
        switch self {
        case .strength: "Strength"
        case .cardio: "Cardio"
        case .mixed: "Mixed"
        case .light: "Light"
        case .rest: "Rest"
        }
    }

    var symbol: String {
        switch self {
        case .strength: "dumbbell.fill"
        case .cardio: "figure.run"
        case .mixed: "bolt.fill"
        case .light: "figure.walk"
        case .rest: "moon.zzz"
        }
    }
}

enum NextDaySuggestionKind: String, CaseIterable, Codable, Equatable, Sendable {
    case strength
    case cardio
    case rest

    var label: String {
        switch self {
        case .strength: "Strength"
        case .cardio: "Cardio"
        case .rest: "Rest"
        }
    }
}

struct NextDaySuggestion: Equatable, Sendable {
    let kind: NextDaySuggestionKind
    let reason: String
    let isLowRecoveryOverride: Bool
    let suggestedSplit: Split?
}

/// Optional per-day passive metrics (steps, active minutes, recovery) keyed by local day start.
struct WeekDayPassiveMetrics: Equatable, Sendable {
    var steps: Int?
    var activeMinutes: Double?
    var recoveryScore: Int?

    init(steps: Int? = nil, activeMinutes: Double? = nil, recoveryScore: Int? = nil) {
        self.steps = steps
        self.activeMinutes = activeMinutes
        self.recoveryScore = recoveryScore
    }
}

/// Classified calendar day with §11 strength vs. cardio strain split and ring fill progress.
struct WeekDayClassification: Equatable, Identifiable, Sendable {
    let date: Date
    let type: WeekDayActivityType
    let isFuture: Bool
    let strengthStrain: Double
    let cardioStrain: Double
    let totalStrain: Double
    let strainTarget: Double
    let activeMinutes: Double
    let workoutCount: Int

    var id: Date { date }
    var isActive: Bool { !isFuture && type.isActive }

    var strengthShare: Double {
        totalStrain > 0 ? min(1.0, max(0.0, strengthStrain / totalStrain)) : 0.0
    }

    var cardioShare: Double {
        totalStrain > 0 ? min(1.0, max(0.0, cardioStrain / totalStrain)) : 0.0
    }

    var ringProgress: Double {
        strainTarget > 0 ? min(1.0, max(0.0, totalStrain / strainTarget)) : 0.0
    }
}

/// Summary of a classified multi-day window (e.g., 7-day Week view or 8-week history) plus tomorrow's suggestion.
struct WeekClassificationSummary: Equatable, Sendable {
    let days: [WeekDayClassification]
    let activeDaysCount: Int
    let nextDaySuggestion: NextDaySuggestion

    var activeDaysLabel: String {
        "\(activeDaysCount) active \(activeDaysCount == 1 ? "day" : "days")"
    }
}

/// Pure, fast (< 300 ms for 8 weeks) Week day classifier & next-day suggestion engine (#92).
/// Reuses #93 `WorkoutAutoRater` and §11 strain formulas without duplicating them.
enum WeekClassifier {
    /// Classifies a single calendar day from its §11 strength & cardio strain components.
    static func classifyDay(
        date: Date,
        sessions: [TrainingSession] = [],
        importedWorkouts: [HealthWorkout] = [],
        passive: WeekDayPassiveMetrics = WeekDayPassiveMetrics(),
        isFuture: Bool = false,
        maxHeartRate: ResolvedMaxHeartRate = .resolve(),
        now: Date = .now
    ) -> WeekDayClassification {
        let strainTarget = TodayScorecardConfig.strainTarget(forRecovery: passive.recoveryScore)
        if isFuture {
            return WeekDayClassification(
                date: date,
                type: .rest,
                isFuture: true,
                strengthStrain: 0,
                cardioStrain: 0,
                totalStrain: 0,
                strainTarget: strainTarget,
                activeMinutes: 0,
                workoutCount: 0
            )
        }

        let visibleImports = HealthWorkout.visible(importedWorkouts, at: max(now, date.addingTimeInterval(86_400)))
        let matches = HealthMatches(sessions: sessions, imports: visibleImports)

        var strengthStrain = 0.0
        var cardioStrain = 0.0
        var workoutMinutes = 0.0
        var workoutCount = 0

        for session in sessions where !session.completed.isEmpty {
            let rating = WorkoutAutoRater.rate(session: session)
            strengthStrain += rating.strainContribution
            workoutMinutes += max(0.0, session.elapsed / 60.0)
            workoutCount += 1
        }

        for workout in matches.standalone {
            let rating = workout.autoRating ?? WorkoutAutoRater.rate(workout: workout, maxHeartRate: maxHeartRate)
            let isStrengthImport = workout.activity == .strength || workout.activity == .core
                || workout.review?.focusTitle != nil
            if isStrengthImport {
                strengthStrain += rating.strainContribution
            } else {
                cardioStrain += rating.strainContribution
            }
            workoutMinutes += max(0.0, workout.duration / 60.0)
            workoutCount += 1
        }

        let stepStrain = Double(max(0, passive.steps ?? 0)) / 1000.0
        cardioStrain += stepStrain

        let totalStrain = strengthStrain + cardioStrain
        let stepMinutes = Double(max(0, passive.steps ?? 0)) / 1000.0 * WeekClassifierConfig.estimatedActiveMinutesPer1000Steps
        let activeMinutes = max(workoutMinutes, passive.activeMinutes ?? max(workoutMinutes, stepMinutes))

        let type = determineType(
            strengthStrain: strengthStrain,
            cardioStrain: cardioStrain,
            totalStrain: totalStrain,
            workoutCount: workoutCount,
            activeMinutes: activeMinutes
        )

        return WeekDayClassification(
            date: date,
            type: type,
            isFuture: false,
            strengthStrain: strengthStrain,
            cardioStrain: cardioStrain,
            totalStrain: totalStrain,
            strainTarget: strainTarget,
            activeMinutes: activeMinutes,
            workoutCount: workoutCount
        )
    }

    /// Classifies an arbitrary calendar window (`windowDays`, e.g., 7 days for Week view or 56 days for 8 weeks)
    /// in `O(N + D)` time and computes the active-days count + next-day suggestion.
    static func classifyRange(
        startDay: Date,
        dayCount: Int,
        today: Date,
        sessions: [TrainingSession] = [],
        importedWorkouts: [HealthWorkout] = [],
        passiveByDay: [Date: WeekDayPassiveMetrics] = [:],
        todayRecovery: Int? = nil,
        preferredNextSplit: Split? = nil,
        maxHeartRate: ResolvedMaxHeartRate = .resolve(),
        calendar: Calendar = .current
    ) -> WeekClassificationSummary {
        let count = max(1, dayCount)
        let normalizedStart = calendar.startOfDay(for: startDay)
        let normalizedToday = calendar.startOfDay(for: today)

        // Ensure we also classify trailing 14 days up to `today` for accurate next-day suggestion.
        let lookbackStart = calendar.date(
            byAdding: .day,
            value: -(WeekClassifierConfig.patternLookbackDays - 1),
            to: normalizedToday
        ) ?? normalizedToday
        let earliestNeeded = min(normalizedStart, lookbackStart)
        let requestedEnd = calendar.date(byAdding: .day, value: count, to: normalizedStart) ?? normalizedStart
        let latestNeeded = max(requestedEnd, calendar.date(byAdding: .day, value: 1, to: normalizedToday) ?? normalizedToday)

        // Pre-deduplicate once across the entire dataset (O(N)).
        let visibleImports = HealthWorkout.visible(importedWorkouts, at: max(today, latestNeeded))
        let matches = HealthMatches(sessions: sessions, imports: visibleImports)

        // Bucket sessions and standalone imports by local start-of-day in a single O(N) pass.
        var sessionsByDay: [Date: [TrainingSession]] = [:]
        for session in sessions where !session.completed.isEmpty {
            let anchor = session.finishedAt ?? session.startedAt
            guard anchor >= earliestNeeded && anchor < latestNeeded else { continue }
            let day = calendar.startOfDay(for: anchor)
            sessionsByDay[day, default: []].append(session)
        }

        var importsByDay: [Date: [HealthWorkout]] = [:]
        for workout in matches.standalone {
            guard workout.startedAt >= earliestNeeded && workout.startedAt < latestNeeded else { continue }
            let day = calendar.startOfDay(for: workout.startedAt)
            importsByDay[day, default: []].append(workout)
        }

        // Normalize passiveByDay keys once.
        var normalizedPassive: [Date: WeekDayPassiveMetrics] = [:]
        normalizedPassive.reserveCapacity(passiveByDay.count)
        for (date, value) in passiveByDay {
            normalizedPassive[calendar.startOfDay(for: date)] = value
        }

        func buildDay(_ day: Date) -> WeekDayClassification {
            let isFuture = day > normalizedToday
            let daySessions = sessionsByDay[day] ?? []
            let dayImports = importsByDay[day] ?? []
            let passive = normalizedPassive[day] ?? WeekDayPassiveMetrics()
            let strainTarget = TodayScorecardConfig.strainTarget(forRecovery: passive.recoveryScore)
            if isFuture {
                return WeekDayClassification(
                    date: day,
                    type: .rest,
                    isFuture: true,
                    strengthStrain: 0,
                    cardioStrain: 0,
                    totalStrain: 0,
                    strainTarget: strainTarget,
                    activeMinutes: 0,
                    workoutCount: 0
                )
            }
            var strengthStrain = 0.0
            var cardioStrain = 0.0
            var workoutMinutes = 0.0
            var workoutCount = 0

            for session in daySessions {
                let rating = WorkoutAutoRater.rate(session: session)
                strengthStrain += rating.strainContribution
                workoutMinutes += max(0.0, session.elapsed / 60.0)
                workoutCount += 1
            }
            for workout in dayImports {
                let rating = workout.autoRating ?? WorkoutAutoRater.rate(workout: workout, maxHeartRate: maxHeartRate)
                let isStrengthImport = workout.activity == .strength || workout.activity == .core
                    || workout.review?.focusTitle != nil
                if isStrengthImport {
                    strengthStrain += rating.strainContribution
                } else {
                    cardioStrain += rating.strainContribution
                }
                workoutMinutes += max(0.0, workout.duration / 60.0)
                workoutCount += 1
            }

            let stepStrain = Double(max(0, passive.steps ?? 0)) / 1000.0
            cardioStrain += stepStrain
            let totalStrain = strengthStrain + cardioStrain
            let stepMinutes = Double(max(0, passive.steps ?? 0)) / 1000.0 * WeekClassifierConfig.estimatedActiveMinutesPer1000Steps
            let activeMinutes = max(workoutMinutes, passive.activeMinutes ?? max(workoutMinutes, stepMinutes))

            let type = determineType(
                strengthStrain: strengthStrain,
                cardioStrain: cardioStrain,
                totalStrain: totalStrain,
                workoutCount: workoutCount,
                activeMinutes: activeMinutes
            )
            return WeekDayClassification(
                date: day,
                type: type,
                isFuture: false,
                strengthStrain: strengthStrain,
                cardioStrain: cardioStrain,
                totalStrain: totalStrain,
                strainTarget: strainTarget,
                activeMinutes: activeMinutes,
                workoutCount: workoutCount
            )
        }

        var classifiedCache: [Date: WeekDayClassification] = [:]
        classifiedCache.reserveCapacity(count + WeekClassifierConfig.patternLookbackDays)

        var requestedDays: [WeekDayClassification] = []
        requestedDays.reserveCapacity(count)
        for offset in 0..<count {
            let day = calendar.date(byAdding: .day, value: offset, to: normalizedStart)
                ?? normalizedStart.addingTimeInterval(Double(offset) * 86_400)
            let norm = calendar.startOfDay(for: day)
            let entry = classifiedCache[norm] ?? buildDay(norm)
            classifiedCache[norm] = entry
            requestedDays.append(entry)
        }

        var lookbackDays: [WeekDayClassification] = []
        lookbackDays.reserveCapacity(WeekClassifierConfig.patternLookbackDays)
        for offset in 0..<WeekClassifierConfig.patternLookbackDays {
            let day = calendar.date(byAdding: .day, value: offset, to: lookbackStart)
                ?? lookbackStart.addingTimeInterval(Double(offset) * 86_400)
            let norm = calendar.startOfDay(for: day)
            let entry = classifiedCache[norm] ?? buildDay(norm)
            classifiedCache[norm] = entry
            lookbackDays.append(entry)
        }

        let effectiveRecovery = todayRecovery ?? normalizedPassive[normalizedToday]?.recoveryScore
        let suggestion = suggestNextDay(
            recentDays: lookbackDays,
            todayRecovery: effectiveRecovery,
            preferredNextSplit: preferredNextSplit
        )
        let activeCount = requestedDays.filter(\.isActive).count

        return WeekClassificationSummary(
            days: requestedDays,
            activeDaysCount: activeCount,
            nextDaySuggestion: suggestion
        )
    }

    /// Suggests tomorrow's activity type (`strength`, `cardio`, or `rest`) from the
    /// last 14 days' alternation pattern and today's recovery (rest if recovery < 40).
    static func suggestNextDay(
        recentDays: [WeekDayClassification],
        todayRecovery: Int?,
        preferredNextSplit: Split? = nil
    ) -> NextDaySuggestion {
        // 1. Recovery gate: below 40 always suggests Rest.
        if let recovery = todayRecovery, recovery < WeekClassifierConfig.lowRecoveryRestThreshold {
            return NextDaySuggestion(
                kind: .rest,
                reason: "Recovery is \(recovery) (below \(WeekClassifierConfig.lowRecoveryRestThreshold)) — take a rest day.",
                isLowRecoveryOverride: true,
                suggestedSplit: nil
            )
        }

        let history = recentDays.filter { !$0.isFuture }.suffix(WeekClassifierConfig.patternLookbackDays)
        guard let latest = history.last else {
            return NextDaySuggestion(
                kind: .strength,
                reason: "Ready for your next strength session.",
                isLowRecoveryOverride: false,
                suggestedSplit: preferredNextSplit
            )
        }

        func bucket(_ type: WeekDayActivityType) -> NextDaySuggestionKind {
            switch type {
            case .strength, .mixed: .strength
            case .cardio: .cardio
            case .rest, .light: .rest
            }
        }

        let seq = history.map { bucket($0.type) }
        let todayBucket = seq.last!

        // 2. Count observed transitions from today's bucket across the 14-day window.
        var transitions: [NextDaySuggestionKind: Int] = [:]
        if seq.count >= 2 {
            for i in 0..<(seq.count - 1) where seq[i] == todayBucket {
                transitions[seq[i + 1], default: 0] += 1
            }
        }

        if let (bestNext, bestCount) = transitions.max(by: { lhs, rhs in
            if lhs.value != rhs.value { return lhs.value < rhs.value }
            // Deterministic tie-break: strength > cardio > rest
            let order: [NextDaySuggestionKind] = [.rest, .cardio, .strength]
            return (order.firstIndex(of: lhs.key) ?? 0) < (order.firstIndex(of: rhs.key) ?? 0)
        }), bestCount > 0 {
            return NextDaySuggestion(
                kind: bestNext,
                reason: "Follows your recent 14-day training rhythm.",
                isLowRecoveryOverride: false,
                suggestedSplit: bestNext == .strength ? preferredNextSplit : nil
            )
        }

        // 3. Fallback alternation when no prior transition from today's bucket exists yet.
        let hasCardioInWindow = seq.contains(.cardio)
        let activeStreak = history.reversed().prefix(while: { $0.type != .rest }).count
        let fallbackKind: NextDaySuggestionKind
        switch latest.type {
        case .strength:
            fallbackKind = hasCardioInWindow ? .cardio : (activeStreak >= 2 ? .rest : .strength)
        case .cardio:
            fallbackKind = .strength
        case .mixed:
            fallbackKind = .rest
        case .rest, .light:
            let lastSubstantive = history.reversed().first { $0.type == .strength || $0.type == .cardio }?.type
            fallbackKind = (lastSubstantive == .strength && hasCardioInWindow) ? .cardio : .strength
        }

        return NextDaySuggestion(
            kind: fallbackKind,
            reason: "Alternates with your recent training.",
            isLowRecoveryOverride: false,
            suggestedSplit: fallbackKind == .strength ? preferredNextSplit : nil
        )
    }

    private static func determineType(
        strengthStrain: Double,
        cardioStrain: Double,
        totalStrain: Double,
        workoutCount: Int,
        activeMinutes: Double
    ) -> WeekDayActivityType {
        // Rest: no workout and fewer than 20 active minutes.
        if workoutCount == 0 && activeMinutes < WeekClassifierConfig.restMaxActiveMinutes {
            return .rest
        }

        let hasStrength = strengthStrain > 0
        let hasCardio = cardioStrain > 0
        let strengthShare = totalStrain > 0 ? (strengthStrain / totalStrain) : 0.0
        let cardioShare = totalStrain > 0 ? (cardioStrain / totalStrain) : 0.0

        // Strength day: >= 60% strength share AND meets strength strain floor.
        if strengthShare >= WeekClassifierConfig.dominantShareThreshold
            && strengthStrain >= WeekClassifierConfig.minimumStrengthStrain {
            return .strength
        }

        // Cardio day: >= 60% cardio share AND meets cardio strain floor.
        if cardioShare >= WeekClassifierConfig.dominantShareThreshold
            && cardioStrain >= WeekClassifierConfig.minimumCardioStrain {
            return .cardio
        }

        // Mixed day: both strength and cardio present, neither reaches 60%, and combined strain meets floor.
        if hasStrength && hasCardio
            && strengthShare < WeekClassifierConfig.dominantShareThreshold
            && cardioShare < WeekClassifierConfig.dominantShareThreshold
            && totalStrain >= WeekClassifierConfig.minimumStrengthStrain {
            return .mixed
        }

        // Light day: active (workout or >= 20 active min) but below strength/cardio thresholds (e.g. walk-only).
        return .light
    }
}

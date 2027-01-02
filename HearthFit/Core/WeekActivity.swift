import Foundation

/// Identity (glyph and theme token) is separate from a day's load classification.
enum WeekActivity: String, CaseIterable, Sendable {
    case push = "Push", pull = "Pull", legs = "Legs", upper = "Upper", lower = "Lower"
    case fullBody = "Full body", cardio = "Cardio", rest = "Rest"

    init(split: Split) {
        switch split {
        case .push: self = .push
        case .pull: self = .pull
        case .legs: self = .legs
        case .upper: self = .upper
        case .lower: self = .lower
        case .full, .fresh, .light: self = .fullBody
        }
    }

    init(workout: HealthWorkout) {
        if workout.activity == .strength || workout.activity == .core {
            self = .fullBody
        } else if !workout.activity.isCardio || workout.isDayWalk {
            self = .rest
        } else {
            self = .cardio
        }
    }

    init?(group: TrainingGroup) {
        switch group {
        case .push: self.init(split: .push)
        case .pull: self.init(split: .pull)
        case .legs: self.init(split: .legs)
        case .core: return nil // Core is tracked separately from split goals.
        }
    }

    var isStrength: Bool { self != .cardio && self != .rest }
}

extension HealthWorkout {
    // HealthKit also maps stairs and elliptical to .legs. Only hikes need a pace check.
    var isDayWalk: Bool {
        if activity == .walk { return true }
        guard activity == .legs, ["hiking", "hike"].contains(title.lowercased()) else { return false }
        guard let distanceMeters, distanceMeters.isFinite, duration > 0 else { return true }
        return distanceMeters / duration <= WeekClassifier.walkingPaceMaxMetersPerSecond
    }
}

enum WeekDayKind: String, Sendable {
    case strength = "Strength", cardio = "Cardio", mixed = "Mixed", rest = "Rest"
    case missing = "No data", planned = "Not logged", ahead = "Ahead"
}

struct WeekDayReadings {
    var steps: Int?
    var activeMinutes: Int?
    var sleepMinutes: Int?
    var recovery: Int?
    var planned = false
    var canonicalLoad: Double?
    var authoritative = false
}

struct WeekSession: Equatable, Sendable {
    let activity: WeekActivity
    let name: String
    let minutes: Int
    let strain: Double
}

struct WeekActivityDay: Identifiable {
    let date: Date
    let timeline: TodayTimelineSnapshot
    let workouts: [HealthWorkout]
    let readings: WeekDayReadings
    let sessions: [WeekSession]
    let sets: Int
    let inProgress: Bool
    let kind: WeekDayKind
    let strength: Double
    let cardio: Double
    let total: Double
    let minutes: Int

    var id: Date { date }
    var trainingStrain: Double { strength + cardio }
    var target: Double { TodayScorecardConfig.strainTarget(forRecovery: readings.recovery) }
    var active: Bool { minutes > 0 || sets > 0 || total > 0 }
    var strengthActivity: WeekActivity? { sessions.first { $0.activity.isStrength }?.activity }
    var cardioActivity: WeekActivity? { cardio > 0 ? .cardio : nil }
    var trainingSessions: [WeekSession] { sessions.filter { $0.activity != .rest } }
    var walkMinutes: Int? {
        let seconds = workouts.filter(\.isDayWalk).reduce(0) { $0 + $1.duration }
        return seconds > 0 ? max(1, Int((seconds / 60).rounded())) : nil
    }

    var activity: WeekActivity? {
        if kind == .rest { return .rest }
        if kind == .cardio { return .cardio }
        return strengthActivity
    }

    init(timeline: TodayTimelineSnapshot, readings: WeekDayReadings, sessions: [WeekSession],
         sets: Int, inProgress: Bool = false, future: Bool = false, workouts: [HealthWorkout] = []) {
        self.workouts = workouts
        self.timeline = timeline
        date = timeline.dayStart
        self.readings = readings
        self.sessions = sessions
        self.sets = sets
        self.inProgress = inProgress
        strength = sessions.filter { $0.activity.isStrength }.reduce(0) { $0 + $1.strain }
        // Only training draws arcs. Keep the full additive load for strain and calories.
        cardio = sessions.filter { $0.activity == .cardio }.reduce(0) { $0 + $1.strain }
        if readings.authoritative {
            total = readings.canonicalLoad ?? 0
        } else {
            total = strength + sessions.filter { !$0.activity.isStrength }.reduce(0) { $0 + $1.strain }
                + Double(max(0, readings.steps ?? 0)) / 1000
        }
        minutes = max(readings.activeMinutes ?? 0, sessions.reduce(0) { $0 + $1.minutes })
        if future {
            kind = .ahead
        } else if sessions.isEmpty && readings.steps == nil && readings.activeMinutes == nil &&
                    readings.sleepMinutes == nil && readings.recovery == nil {
            kind = readings.planned ? .planned : .missing
        } else {
            kind = WeekClassifier.classify(lifting: sessions.contains { $0.activity.isStrength },
                                           aerobic: sessions.contains { $0.activity == .cardio })
        }
    }
}

enum WeekClassifier {
    static let walkingPaceMaxMetersPerSecond = 2.0
    static let recoveryFloor = 40
    static let historyDays = 14

    /// A recorded day's type depends on workouts, independently of strain and step totals.
    static func classify(lifting: Bool, aerobic: Bool) -> WeekDayKind {
        if lifting && aerobic { return .mixed }
        if lifting { return .strength }
        return aerobic ? .cardio : .rest
    }

    /// Learn transitions only between adjacent recorded days. Missing days never imply rest.
    static func suggest(history: [WeekDayKind], recovery: Int?, nextSplit: Split) -> WeekActivity? {
        if let recovery, recovery < recoveryFloor { return .rest }
        let days = history.suffix(historyDays)
        let training = WeekActivity(split: nextSplit)
        guard let last = days.last, days.filter({ $0.isRecorded }).count >= 3 else { return nil }
        let matches = zip(days, days.dropFirst()).compactMap { previous, next in
            previous == last && previous.isRecorded && next.isRecorded ? next : nil
        }
        // Prefer the most recent transition on ties.
        let counts = Dictionary(grouping: matches, by: { $0 }).mapValues(\.count)
        let prediction = matches.reversed().max { counts[$0, default: 0] < counts[$1, default: 0] }
        switch prediction {
        case .rest: return .rest
        case .cardio: return .cardio
        default: return training
        }
    }
}

extension WeekDayKind {
    var isRecorded: Bool { self != .missing && self != .planned && self != .ahead }
}

struct WeekActivitySummary {
    let days: [WeekActivityDay]
    let suggestion: WeekActivity?
    let tomorrow: Date?
    let lastTrainedDaysAgo: Int?
    let selectedDate: Date?
    var activeDays: Int { days.count(where: \.active) }

    init(at date: Date, now: Date, sessions: [TrainingSession], active: TrainingSession? = nil,
         imports: [HealthWorkout], readings: [Date: WeekDayReadings] = [:], nextSplit: Split,
         unit: DistanceUnit = .miles, calendar: Calendar = .current, rolling: Bool = false) {
        let today = calendar.startOfDay(for: now)
        tomorrow = calendar.date(byAdding: .day, value: 1, to: today)
        let start = rolling ? calendar.date(byAdding: .day, value: -6, to: calendar.startOfDay(for: date))!
            : calendar.dateInterval(of: .weekOfYear, for: date)?.start ?? calendar.startOfDay(for: date)
        let dates = (0..<7).compactMap { calendar.date(byAdding: .day, value: $0, to: start) }
        let current = dates.contains(today)
        let recent = current ? (0..<WeekClassifier.historyDays).compactMap {
            calendar.date(byAdding: .day, value: -$0, to: today)
        }.reversed().map { $0 } : []
        let range = Set(dates + recent)
        let all = sessions + [active].compactMap { $0 }
        let byDay = Dictionary(grouping: all) { calendar.startOfDay(for: rolling ? $0.startedAt : ($0.finishedAt ?? $0.startedAt)) }
        let visible = HealthWorkout.visible(imports, at: now)
        let standalone = rolling ? visible : HealthMatches(sessions: all, imports: visible).standalone
        let byStart = Dictionary(grouping: standalone) { calendar.startOfDay(for: $0.startedAt) }
        var result: [Date: WeekActivityDay] = [:]
        for day in range {
            let future = day > today
            let local = future ? [] : byDay[day, default: []]
            let workouts = future ? [] : byStart[day, default: []]
            var signals = future ? WeekDayReadings() : readings[day, default: WeekDayReadings()]
            signals.authoritative = rolling
            let timeline = TodayTimelineBuilder.build(now: day == today ? now : day, sessions: local,
                importedWorkouts: workouts, stepsToday: signals.steps, unit: unit, calendar: calendar)
            var entries = timeline.pastItems.compactMap { item -> WeekSession? in
                if let session = local.first(where: { $0.id == item.sessionId }) {
                    let type = WeekActivity(split: session.plan.split)
                    return WeekSession(activity: type, name: type.rawValue,
                        minutes: Int((session.elapsed / 60).rounded()), strain: item.strainContribution)
                }
                guard let workout = workouts.first(where: { $0.id == item.importedWorkoutId }) else { return nil }
                let type = WeekActivity(workout: workout)
                return WeekSession(activity: type,
                    name: workout.activity == .walk ? "Walk" : (type.isStrength ? "Strength" : workout.title),
                    minutes: Int((workout.duration / 60).rounded()), strain: item.strainContribution)
            }
            let running = day == today && active != nil
            if running, let active, active.completed.isEmpty {
                let type = WeekActivity(split: active.plan.split)
                entries.append(WeekSession(activity: type, name: type.rawValue, minutes: 0, strain: 0))
            }
            result[day] = WeekActivityDay(timeline: timeline, readings: signals, sessions: entries,
                sets: local.reduce(0) { $0 + $1.workingSets.count }, inProgress: running, future: future, workouts: workouts)
        }
        let week = dates.compactMap { result[$0] }
        days = week
        selectedDate = week.last { $0.active || $0.inProgress }?.date ?? (current ? today : dates.last)
        let recommendation = current ? WeekClassifier.suggest(history: recent.compactMap { result[$0]?.kind },
            recovery: readings[today]?.recovery, nextSplit: nextSplit) : nil
        suggestion = recommendation
        if let recommendation, recommendation.isStrength {
            lastTrainedDaysAgo = recent.reversed().firstIndex { date in
                result[date]?.sessions.contains { $0.activity == recommendation } == true
            }.map { recent.distance(from: $0.base, to: recent.endIndex) }
        } else {
            lastTrainedDaysAgo = nil
        }
    }
}

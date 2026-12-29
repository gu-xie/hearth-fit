import Foundation

enum JournalWorkout: Identifiable {
    case local(TrainingSession)
    case imported(HealthWorkout)

    var id: String {
        switch self {
        case .local(let session): "local." + session.id.uuidString
        case .imported(let workout): "health." + workout.id.uuidString
        }
    }

    var start: Date {
        switch self {
        case .local(let session): session.startedAt
        case .imported(let workout): workout.startedAt
        }
    }

    var elapsed: TimeInterval {
        switch self {
        case .local(let session): session.elapsed
        case .imported(let workout): workout.duration
        }
    }

    func matches(_ term: String) -> Bool {
        if term.isEmpty { return true }
        switch self {
        case .local(let session):
            return session.review?.matches(term) == true
                || session.plan.split.rawValue.localizedCaseInsensitiveContains(term)
                || session.plan.gym.name.localizedCaseInsensitiveContains(term)
                || session.completed.contains {
                    $0.exercise.title.localizedCaseInsensitiveContains(term)
                        || $0.exercise.muscle.rawValue.localizedCaseInsensitiveContains(term)
                }
        case .imported(let workout):
            return workout.review?.matches(term) == true
                || workout.title.localizedCaseInsensitiveContains(term)
                || workout.source.localizedCaseInsensitiveContains(term)
                || "Apple Health".localizedCaseInsensitiveContains(term)
        }
    }
}

extension TrainingSession {
    var elapsed: TimeInterval { max(0, (finishedAt ?? startedAt).timeIntervalSince(startedAt)) }
}

struct TrainingJourney {
    enum Period: String, CaseIterable {
        case month = "30 days", year = "12 months", all = "All time"
    }

    struct Bucket: Identifiable {
        let id: Date
        var local = 0
        var imported = 0
        var total: Int { local + imported }
    }

    let linked: [UUID: HealthWorkout]
    let entries: [JournalWorkout]
    let buckets: [Bucket]
    let unit: Calendar.Component
    let elapsed: TimeInterval
    let workingSets: Int
    let days: Int
    let localCount: Int
    let importedCount: Int

    init(sessions: [TrainingSession], imports: [HealthWorkout], period: Period, search: String,
         at date: Date = .now, calendar: Calendar = .current) {
        let term = search.trimmingCharacters(in: .whitespacesAndNewlines)
        let matches = HealthMatches(sessions: sessions, imports: imports)
        linked = matches.linked
        let all = (sessions.map(JournalWorkout.local) + matches.standalone.map(JournalWorkout.imported))
            .filter { entry in
                if entry.matches(term) { return true }
                if case .local(let session) = entry, let workout = matches.linked[session.id] {
                    return JournalWorkout.imported(workout).matches(term)
                }
                return false
            }.sorted { $0.start > $1.start }
        let component: Calendar.Component
        let length: Int
        switch period {
        case .month: component = .day; length = 30
        case .year: component = .month; length = 12
        case .all:
            let oldest = all.last?.start ?? date
            let start = calendar.dateInterval(of: .month, for: oldest)?.start ?? oldest
            let months = calendar.dateComponents([.month], from: start, to: date).month ?? 0
            let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: oldest), to: date).day ?? 0
            if days < 21 { component = .day }
            else if months < 4 { component = .weekOfYear }
            else { component = months >= 24 ? .year : .month }
            let first = calendar.dateInterval(of: component, for: oldest)?.start ?? oldest
            let count = calendar.dateComponents([component], from: first, to: date).value(for: component) ?? 0
            length = min(100, max(component == .day ? 14 : 6, count + 1))
        }
        unit = component
        let end = calendar.dateInterval(of: component, for: date)?.start ?? date
        var bins = (0..<length).reversed().map { offset in
            Bucket(id: calendar.date(byAdding: component, value: -offset, to: end) ?? end)
        }
        let first = bins.first?.id ?? date
        entries = period == .all ? all : all.filter { $0.start >= first }
        var work = 0
        var locals = 0
        var importsCount = 0
        var interval: TimeInterval = 0
        var activeDays: Set<Date> = []
        for item in entries {
            interval += item.elapsed
            activeDays.insert(calendar.startOfDay(for: item.start))
            let index = calendar.dateComponents([component], from: first, to: item.start).value(for: component) ?? 0
            switch item {
            case .local(let session):
                locals += 1
                work += session.workingSets.count
                if bins.indices.contains(index) { bins[index].local += 1 }
            case .imported:
                importsCount += 1
                if bins.indices.contains(index) { bins[index].imported += 1 }
            }
        }
        buckets = bins
        days = activeDays.count
        workingSets = work
        elapsed = interval
        localCount = locals
        importedCount = importsCount
    }
}

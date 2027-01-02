import CryptoKit
import Foundation
import PulseBridgeKit

struct ReplicaProjection: Sendable {
    enum Screen: String, CaseIterable {
        case snapshot, today, week, health, muscles
        case month = "journal_30d", year = "journal_12m", all = "journal_all"
    }

    let revision: Int64
    let zone: String
    let calendar: Calendar
    let today: ReplicaDay
    let counts: [String: Int]
    let records: [CanonicalRecord]

    init(revision: Int64, zone: String, records: [CanonicalRecord]) throws {
        guard let timeZone = TimeZone(identifier: zone),
              let today = records.first(where: { $0.kind == .today })?.day,
              let counts = records.first(where: { $0.kind == .sources })?.counts else {
            throw ReplicaFailure.invalidPage
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        self.calendar = calendar
        self.revision = revision
        self.zone = zone
        self.records = records
        self.today = today
        self.counts = counts
    }

    func bounds(_ screen: Screen, through date: Date?) -> (lower: String, upper: String) {
        let end = date ?? VaultTrendsDateFormat.parseDay(today.date, calendar: calendar)!
        let upper = VaultTrendsDateFormat.formatDay(end, calendar: calendar)
        let start: Date? = switch screen {
        case .week: calendar.date(byAdding: .day, value: -7, to: end)
        case .month: calendar.date(byAdding: .day, value: -30, to: end)
        case .year: calendar.date(byAdding: .year, value: -1, to: end)
        default: nil
        }
        let lower = start.map { VaultTrendsDateFormat.formatDay($0, calendar: calendar) } ?? ""
        return (lower, upper)
    }

    func rows(_ screen: Screen, through date: Date? = nil) -> [CanonicalRecord] {
        if screen == .snapshot { return records }
        let (lower, upper) = bounds(screen, through: date)
        return records.filter { row in
            switch screen {
            case .snapshot: return true
            case .today: return row.kind == .today || row.kind == .sources
            case .health: return row.kind == .day || row.kind == .sources
            case .muscles: return row.workout?.sets.isEmpty == false
            case .week, .month, .year, .all:
                guard row.kind == .workout || (screen == .week && row.kind == .day), let day = row.date else { return false }
                return lower < day && day <= upper
            }
        }
    }

    func hash(_ screen: Screen) -> String {
        let list = rows(screen).map(\.semanticJSON).joined(separator: ",")
        let json = #"{"records":[\#(list)],"reporting_time_zone":\#(CanonicalJSON.quote(zone)),"version":1}"#
        return E2EECrypto.hexEncode(Data(SHA256.hash(data: Data(json.utf8))))
    }

    func lastNight(at now: Date) -> ReplicaNight? {
        guard let night = today.sleep, night.endMs <= now.healthMilliseconds,
              now.healthMilliseconds - night.endMs <= 129_600_000,
              today.date == VaultTrendsDateFormat.formatDay(now, calendar: calendar),
              calendar.isDate(Date(timeIntervalSince1970: Double(night.endMs) / 1000), inSameDayAs: now)
        else { return nil }
        return night
    }
}

/// Select the same committed identities used by the parity capture, plus
/// unacknowledged local rows. Never infer a match from time or title.
struct ReplicaSelection {
    let sessions: [TrainingSession]
    let workouts: [HealthWorkout]

    init(_ projection: ReplicaProjection?, screen: ReplicaProjection.Screen, through date: Date,
         sessions: [TrainingSession], workouts: [HealthWorkout], indexedIDs: Set<Data>? = nil) {
        guard let projection else {
            self.sessions = sessions
            self.workouts = workouts
            return
        }
        let selected = indexedIDs ?? Set(projection.rows(screen, through: date)
            .filter { $0.kind == .workout }.map { Data($0.id.utf8) })
        let allLinked = Set(workouts.compactMap(\.linkedSessionID))
        let visible = workouts.filter { item in
            guard let id = item.canonicalID else { return true }
            return selected.contains(Data(id.utf8))
        }
        let selectedLinked = Set(visible.compactMap(\.linkedSessionID))
        self.sessions = sessions.filter { !allLinked.contains($0.id) || selectedLinked.contains($0.id) }
        self.workouts = visible
    }
}

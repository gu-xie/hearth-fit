import Foundation

/// Presentation only. A past reading must never become today's training advice.
struct HealthDetailReading: Equatable {
    let value: Int
    let day: Date
    let label: String
    let historical: Bool

    static func label(
        for day: Date,
        today: Date,
        isReadiness: Bool,
        calendar: Calendar
    ) -> String {
        let readingDay = calendar.startOfDay(for: day)
        let currentDay = calendar.startOfDay(for: today)
        guard readingDay < currentDay else {
            return isReadiness ? "Today" : "Last night"
        }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.dateFormat = "MMM d, yyyy"
        return formatter.string(from: readingDay)
    }

    static func latest(
        current: Int?, series: KeyPath<HealthV5TrendsWindow, HealthV5TrendSeries>,
        repository: any HealthV5TrendsRepository, now: Date, calendar: Calendar
    ) -> Self? {
        let today = calendar.startOfDay(for: now)
        let sleep = series == \.sleepHours
        let readiness = series == \.readiness
        func reading(_ value: Int, day: Date) -> Self {
            let readingDay = calendar.startOfDay(for: day)
            let historical = readingDay < today
            let label = Self.label(for: readingDay, today: today, isReadiness: readiness, calendar: calendar)
            return Self(value: value, day: readingDay, label: label, historical: historical)
        }
        if let current, readiness ? (0...100).contains(current) : current > 0 {
            return reading(current, day: today)
        }
        var best: (value: Int, day: Date)?
        for range in HealthV5TrendRange.allCases {
            let points = repository.window(for: range)[keyPath: series].points
            for (index, point) in points.enumerated() {
                guard let raw = point.value, readiness ? (0...100).contains(raw) : raw > 0,
                      let value = Int(exactly: (sleep ? raw * 60 : raw).rounded()),
                      readiness || value > 0 else { continue }
                let day: Date
                if let date = point.day {
                    day = calendar.startOfDay(for: date)
                } else {
                    // Never infer a date from a downsampled chart or an empty current snapshot.
                    guard points.count == range.dayCount, index < points.count - 1,
                          let date = calendar.date(byAdding: .day, value: index + 1 - points.count, to: today)
                    else { continue }
                    day = date
                }
                guard day <= today, day > (best?.day ?? .distantPast) else { continue }
                best = (value, day)
            }
        }
        return best.map { reading($0.value, day: $0.day) }
    }
}

enum HealthDetailEmptyReason {
    static let notLinked = "Link your local vault to see overnight heart readings."
    static let notLinkedSleep = "Link your local vault to see overnight sleep."
    static let notLinkedReadiness = "Link your local vault to see readiness."
    static let permissionMissing = "Turn on Apple Health read access to see overnight heart readings."
    static let permissionMissingSleep = "Turn on Apple Health read access to see overnight sleep."
    static let permissionMissingReadiness = "Turn on Apple Health read access to see readiness."
    static let offline = "Can't reach your Mac vault"
    static let noReadingsYet = "No readings yet."

    static func resolve(storedReason: String?, connection: HealthV5ConnectionState) -> String {
        switch connection {
        case .notLinked:
            return notLinked
        case .permissionMissing:
            return cleaned(storedReason) ?? permissionMissing
        case .offline:
            return offline
        case .linked:
            return cleaned(storedReason) ?? noReadingsYet
        }
    }

    static func resolveSleep(storedReason: String?, connection: HealthV5ConnectionState) -> String {
        switch connection {
        case .notLinked:
            return notLinkedSleep
        case .permissionMissing:
            return cleaned(storedReason) ?? permissionMissingSleep
        case .offline:
            return offline
        case .linked:
            return cleaned(storedReason) ?? HealthV5Copy.noSleepRecordedLastNight
        }
    }

    static func resolveReadiness(
        readiness: HealthV5ReadinessInput,
        connection: HealthV5ConnectionState
    ) -> String {
        switch connection {
        case .notLinked:
            return notLinkedReadiness
        case .permissionMissing:
            return cleaned(readiness.missingReasonsText)
                ?? cleaned(readiness.reasonSummary)
                ?? permissionMissingReadiness
        case .offline:
            if readiness.recordedNights > 0 && readiness.recordedNights < 7,
               let building = readiness.firstWeekSubtitle {
                return building
            }
            return offline
        case .linked:
            return cleaned(readiness.missingReasonsText)
                ?? readiness.firstWeekSubtitle
                ?? cleaned(readiness.reasonSummary)
                ?? "No score"
        }
    }

    private static func cleaned(_ value: String?) -> String? {
        guard let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty else { return nil }
        return trimmed
    }
}

enum HealthDetailLabels {
    static func readinessOverviewHeader(label: String?) -> String {
        if let label {
            return "Readiness · \(label) · Training estimate"
        }
        return "Readiness · Training estimate"
    }

    static func readinessDetailSubtitle(reading: HealthDetailReading?) -> String {
        reading.map { "\($0.label) · Training estimate" } ?? "Training estimate · 28-day median"
    }

    static func sleepOverviewHeader(label: String?) -> String {
        label.map { "Sleep · \($0)" } ?? "Sleep"
    }

    static func sleepDetailSubtitle(reading: HealthDetailReading?) -> String {
        reading?.label ?? "Sleep and naps"
    }
}

extension HealthV5Snapshot {
    func emptyHRVReason(for method: HealthV5HRVMethod) -> String {
        let methodSeries = method == .sdnn ? separatedHRV.sdnn : separatedHRV.rmssd
        let stored = methodSeries.compactMap(\.unavailableReason).first {
            !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }
        return HealthDetailEmptyReason.resolve(storedReason: stored, connection: connection)
    }

    var emptyRHRReason: String {
        HealthDetailEmptyReason.resolve(storedReason: rhr.unavailableReason, connection: connection)
    }

    var emptySleepReason: String {
        HealthDetailEmptyReason.resolveSleep(storedReason: sleepUnavailableReason, connection: connection)
    }

    var emptyReadinessReason: String {
        HealthDetailEmptyReason.resolveReadiness(readiness: readiness, connection: connection)
    }
}

extension HealthV5Store {
    func detailReading(_ series: KeyPath<HealthV5TrendsWindow, HealthV5TrendSeries>, current: Int?) -> HealthDetailReading? {
        guard snapshot.connection == .linked || snapshot.connection == .offline else { return nil }
        return .latest(current: current, series: series, repository: trendsRepository, now: currentDate, calendar: calendar)
    }
}

extension HealthDetailReading {
    static func preferredMethod(
        sdnn: Self?,
        rmssd: Self?,
        hasSDNN: Bool = false,
        hasRMSSD: Bool = false
    ) -> HealthV5HRVMethod {
        if sdnn != nil || rmssd != nil {
            return (rmssd?.day ?? .distantPast) > (sdnn?.day ?? .distantPast) ? .rmssd : .sdnn
        }
        return (!hasSDNN && hasRMSSD) ? .rmssd : .sdnn
    }
}

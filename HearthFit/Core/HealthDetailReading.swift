import Foundation

/// Presentation only. A past reading must never become today's training advice.
struct HealthDetailReading: Equatable {
    let value: Int
    let day: Date
    let label: String
    let historical: Bool

    static func latest(
        current: Int?, series: KeyPath<HealthV5TrendsWindow, HealthV5TrendSeries>,
        repository: any HealthV5TrendsRepository, now: Date, calendar: Calendar
    ) -> Self? {
        let today = calendar.startOfDay(for: now)
        let sleep = series == \.sleepHours
        let readiness = series == \.readiness
        func reading(_ value: Int, day: Date) -> Self {
            let historical = day < today
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.calendar = calendar
            formatter.timeZone = calendar.timeZone
            formatter.dateFormat = "MMM d, yyyy"
            let label = historical ? formatter.string(from: day) : (readiness ? "Today" : "Last night")
            return Self(value: value, day: day, label: label, historical: historical)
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

extension HealthV5Store {
    func detailReading(_ series: KeyPath<HealthV5TrendsWindow, HealthV5TrendSeries>, current: Int?) -> HealthDetailReading? {
        guard snapshot.connection == .linked || snapshot.connection == .offline else { return nil }
        return .latest(current: current, series: series, repository: trendsRepository, now: currentDate, calendar: calendar)
    }
}

extension HealthDetailReading {
    static func preferredMethod(sdnn: Self?, rmssd: Self?) -> HealthV5HRVMethod {
        (rmssd?.day ?? .distantPast) > (sdnn?.day ?? .distantPast) ? .rmssd : .sdnn
    }
}

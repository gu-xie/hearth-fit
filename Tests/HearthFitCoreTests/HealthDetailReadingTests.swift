import Foundation
import Testing
@testable import HearthFitCore

struct HealthDetailReadingTests {
    private struct History: HealthV5TrendsRepository {
        var points: [HealthV5TrendPoint]
        func window(for range: HealthV5TrendRange) -> HealthV5TrendsWindow {
            guard range == .d7 else { return .empty(range: range) }
            let series = HealthV5TrendSeries(points: points)
            return .init(range: range, readiness: series, sleepHours: series, activityLoad: .empty,
                         hrvSDNN: series, hrvRMSSD: series, rhrBpm: series)
        }
    }

    private var calendar: Calendar {
        var result = Calendar(identifier: .gregorian)
        result.timeZone = TimeZone(identifier: "America/Chicago")!
        return result
    }

    private func date(_ day: Int) -> Date {
        calendar.date(from: DateComponents(year: 2026, month: 3, day: day))!
    }

    private func latest(_ series: KeyPath<HealthV5TrendsWindow, HealthV5TrendSeries>,
                        _ points: [HealthV5TrendPoint], current: Int? = nil) -> HealthDetailReading? {
        .latest(current: current, series: series, repository: History(points: points), now: date(9), calendar: calendar)
    }

    @Test func latestCompletedDaySkipsMissingFutureAndUnorderedReadings() {
        let points: [HealthV5TrendPoint] = [
            .init(id: "empty", label: "Today", value: nil, day: date(9)),
            .init(id: "latest", label: "Sun", value: 72, day: date(8)),
            .init(id: "old", label: "Mon", value: 44, day: date(2)),
            .init(id: "future", label: "Tue", value: 91, day: date(10))
        ]
        for series in [\HealthV5TrendsWindow.readiness, \.hrvSDNN, \.hrvRMSSD, \.rhrBpm] {
            let result = latest(series, points)
            #expect(result?.day == date(8))
            #expect(result?.label == "Mar 8, 2026")
            #expect(result?.value == 72)
        }
    }

    @Test func dailySleepSkipsEmptyTodayAcrossDaylightSaving() {
        let points = (0..<7).map { HealthV5TrendPoint(id: String($0), label: "", value: $0 == 5 ? 7.5 : nil) }
        let sleep = latest(\.sleepHours, points)
        #expect(sleep?.value == 450)
        #expect(sleep?.label == "Mar 8, 2026")
        #expect(latest(\.sleepHours, points, current: 420)?.label == "Last night")
        #expect(latest(\.readiness, points, current: 0)?.label == "Today")
    }

    @Test func noReadingOrAmbiguousChartDoesNotInventADate() {
        #expect(latest(\.readiness, []) == nil)
        #expect(latest(\.sleepHours, [.init(id: "x", label: "Week", value: 8)]) == nil)
        #expect(latest(\.rhrBpm, [.init(id: "x", label: "", value: 0, day: date(8))]) == nil)
    }

    @Test func mostRecentHRVMethodWinsWithoutCombiningSeries() {
        let old = latest(\.hrvSDNN, [.init(id: "s", label: "", value: 40, day: date(5))])
        let recent = latest(\.hrvRMSSD, [], current: 62)
        #expect(HealthDetailReading.preferredMethod(sdnn: old, rmssd: recent) == .rmssd)
        #expect(HealthDetailReading.preferredMethod(sdnn: nil, rmssd: recent) == .rmssd)
        #expect(HealthDetailReading.preferredMethod(sdnn: recent, rmssd: old) == .sdnn)
    }
}

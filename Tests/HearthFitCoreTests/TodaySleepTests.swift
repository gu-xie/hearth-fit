import Foundation
import XCTest
@testable import HearthFitCore

final class TodaySleepTests: XCTestCase {
    private struct Vector: Decodable {
        struct Row: Decodable {
            let source: String
            let start_ms, end_ms, asleep_ms: Int64
            let detailed, main: Bool
        }
        let name, zone: String
        let now_ms: Int64
        let sessions: [Row]
        let expected, wake, bedtime: Int?
    }

    func testSharedLastNightContract() throws {
        let path = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("vault/contracts/today-last-night.json")
        for v in try JSONDecoder().decode([Vector].self, from: Data(contentsOf: path)) {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = try XCTUnwrap(TimeZone(identifier: v.zone))
            let now = Date(timeIntervalSince1970: Double(v.now_ms) / 1000)
            let mains = v.sessions.filter(\.main).map { row in
                let session = CanonicalSleepSessionDetail(date: VaultTrendsDateFormat.formatDay(now, calendar: calendar),
                    startMs: row.start_ms, endMs: row.end_ms, asleepDurationMs: row.asleep_ms,
                    stages: row.detailed ? [.init(startMs: row.start_ms, endMs: row.end_ms, stage: "deep")] : [],
                    startZoneOffsetSec: nil, endZoneOffsetSec: nil, tzName: nil,
                    startOffsetSupplied: nil, endOffsetSupplied: nil, report: nil)
                var night = SleepNight(session, goal: 480, zone: calendar.timeZone)
                night.source = row.source
                return night
            }
            let result = TodaySleep.select(mains, now: now, calendar: calendar)
            XCTAssertEqual(result?.night.source, v.expected.map { v.sessions[$0].source }, v.name)
            XCTAssertEqual(result?.wake, v.wake, v.name)
            XCTAssertEqual(result?.bedtime(goal: 480), v.bedtime, v.name)
        }
    }

    @MainActor
    func testTodayRollsOverWithoutChangingHistory() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "America/Chicago"))
        let now = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 10, day: 15, hour: 16)))
        let store = HealthV5Store(clock: { now }, calendar: calendar)
        store.applyDebugLaunch(["-healthv5-state", "normal", "-sleep-fixture", "normal"])
        let today = store.todayHealth(at: now)
        XCTAssertEqual(today.recovery, 82)
        XCTAssertEqual(today.snapshot.bedtime.wakeTimeText, "7:10 AM")
        XCTAssertEqual(today.snapshot.bedtime.targetTimeText, "11:10 PM")
        let midnight = try XCTUnwrap(calendar.date(byAdding: .day, value: 1, to: calendar.startOfDay(for: now)))
        let tomorrow = store.todayHealth(at: midnight)
        XCTAssertNil(tomorrow.sleep)
        XCTAssertNil(tomorrow.recovery)
        XCTAssertNil(tomorrow.snapshot.bedtime.wakeTimeText)
        XCTAssertNil(tomorrow.snapshot.bedtime.targetTimeText)
        XCTAssertEqual(tomorrow.snapshot.bedtimeSurfaceSubtitle, "No sleep recorded last night")
        XCTAssertEqual(store.sleepHistory.latest?.minutes, 440)
    }
}

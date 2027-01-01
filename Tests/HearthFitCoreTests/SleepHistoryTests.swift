import Foundation
import Testing
@testable import HearthFitCore

struct SleepHistoryTests {
    private var calendar: Calendar {
        var value = Calendar(identifier: .gregorian)
        value.timeZone = TimeZone(secondsFromGMT: 0)!
        return value
    }
    private var now: Date { calendar.date(from: DateComponents(year: 2026, month: 10, day: 15, hour: 16))! }
    private func fixture(_ scenario: String) -> SleepHistory {
        SleepFixture.history(now: now, calendar: calendar, goal: 480, scenario: scenario)
    }

    @Test func sharedNightSelectionAndChart() throws {
        let history = fixture("normal")
        let night = try #require(history.latest)
        #expect(history.days.count == 90)
        #expect(night.minutes == 440)
        #expect(night.goalPercent == 92)
        #expect(night.headline == "Solid sleep with a long morning pause")
        #expect(night.percentages.mapValues { Int($0.rounded()) } == ["core": 48, "deep": 14, "rem": 39])
        #expect(night.pauses?.count == 1)
        #expect(night.metric("continuity_percent")?.rounded() == 90)
        #expect(night.metric("efficiency_percent") == 80)
        #expect(fixture("missing-vitals").latest?.metric("efficiency_percent") == nil)
        #expect(night.segment(at: night.initialCursor)?.stage == "awake")
        #expect(night.pulse(at: night.initialCursor) == 66)
        #expect(night.pulse(at: 200.0 / 490) == nil)
        #expect(night.vitals?.readings["heart_rate"]?.series?.filter(\.breakBefore).count == 1)
        #expect(night.vitals?.readings["sdnn"]?.value == 62)
        #expect(night.vitals?.readings["rmssd"] == nil)
        #expect(night.vitals?.readings["skin_temperature"]?.kind == "wrist_change_28d")
        #expect(night.otherRecordings.count == 1)
        #expect(night.source == "Apple Watch")
        #expect(night.baseline.count == 28)
        #expect(history.selected("2026-10-13")?.night?.goalPercent == 100)
        #expect(history.selected("2026-10-12")?.night?.goalPercent == 75)
        #expect(history.selected("2026-10-11")?.night?.goalPercent == 100)
        #expect(history.selected("deleted")?.night?.date == night.date)
        #expect(history.days.filter { $0.night == nil }.count == 2)
    }

    @Test func overnightVitalsRemainIndependent() throws {
        let both = try #require(fixture("both-hrv").latest?.vitals?.readings)
        #expect(both["sdnn"]?.value == 62)
        #expect(both["rmssd"]?.value == 41)
        #expect(both["respiratory_rate"]?.value == 14.2)
        #expect(both["oxygen_saturation"]?.value == 97)
        let change = try #require(both["skin_temperature"]?.value)
        #expect(abs(change - 0.1) < 0.001)
        let rmssd = try #require(fixture("rmssd-only").latest?.vitals?.readings)
        #expect(rmssd["rmssd"]?.value == 41)
        #expect(rmssd["sdnn"] == nil)
        #expect(fixture("missing-vitals").latest?.vitals?.readings.isEmpty == true)
        #expect(fixture("6").latest?.vitals?.missing["skin_temperature"] == "Fewer than 7 wrist temperature nights")
    }

    @Test func calendarWindowAndMissingData() throws {
        let six = try #require(fixture("6").latest)
        let seven = try #require(fixture("7").latest)
        #expect(six.baseline.count == 6 && six.baseline.average == nil && six.baseline.p25 == nil)
        #expect(seven.baseline.count == 7 && seven.baseline.average != nil)
        let history = fixture("split")
        let night = try #require(history.latest)
        let prior = history.days.dropLast().suffix(30).compactMap { $0.night?.session.asleepDurationMs }.sorted()
        #expect(night.baseline.average == Double(prior.reduce(0, +)) / Double(prior.count))
        #expect(night.baseline.p25 == Double(prior[6]) * 0.25 + Double(prior[7]) * 0.75)
        #expect(night.goalPercent == 92)
        #expect(history.selected(nil)?.naps.map(\.minutes) == [80, 32])
        #expect(history.selected(nil)?.naps.first?.splitGap == 3_600_000)
        #expect(fixture("late").latest?.date == "2026-10-14")
        #expect(fixture("naps").selected(nil)?.night == nil)
        #expect(fixture("naps").selected(nil)?.naps.count == 1)
        let unstaged = try #require(fixture("unstaged").latest)
        #expect(unstaged.totals["deep"] == nil && unstaged.percentages["rem"] == nil)
        #expect(unstaged.totals["unknown"] == 1_200_000)
        #expect(unstaged.pauses == nil)
        #expect(unstaged.segment(at: 0.45)?.label == "No data")
    }

    @Test func scheduleUsesCircularDistanceAndExcludesOffsetChanges() {
        let nights = [1435, 5, 1430, 0, 0, 10, 5, 450].map { time in
            let start = Int64(time) * 60_000
            let session = CanonicalSleepSessionDetail(date: "2026-10-01", startMs: start,
                endMs: start + 28_800_000, asleepDurationMs: 28_800_000, inBedDurationMs: nil, stages: nil,
                startZoneOffsetSec: 0, endZoneOffsetSec: time == 450 ? 3600 : 0, tzName: nil,
                startOffsetSupplied: true, endOffsetSupplied: true, report: nil)
            return SleepNight(session, goal: 480, zone: calendar.timeZone)
        }
        let schedule = SleepSchedule(nights: nights)
        #expect(schedule.count == 7 && schedule.onsetVariationMinutes == 5 && schedule.wakeVariationMinutes == 5)
        #expect(SleepSchedule(nights: Array(nights.dropFirst())).onsetVariationMinutes == nil)
    }
}

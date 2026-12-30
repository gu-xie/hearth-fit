import Foundation
import Testing
@testable import HearthFitCore

struct VaultHealthTests {
    @Test func onlyVaultComponentsAffectVitalScores() throws {
        var metrics = try #require(HealthDashboard.sample().measurements)
        metrics.today.hrv[.watchSDNN] = 30
        metrics.today.restingBPM = 90
        #expect(metrics.readiness(goal: SleepGoal()) == .score(82))
        metrics.components = VaultReadinessComponents(hrvScores: [.watchSDNN: 50], restingScore: 50)
        #expect(metrics.readiness(goal: SleepGoal()) == .score(64))
        metrics.components.hrvScores[.watchSDNN] = nil
        #expect(metrics.readiness(goal: SleepGoal()) == .unavailable("Missing HRV score"))
    }

    @Test func independentBaselineWindows() throws {
        var metrics = try #require(HealthDashboard.sample().measurements)
        metrics.history = Array(repeating: HealthDay(hrv: [.watchSDNN: 60]), count: 7)
            + Array(repeating: HealthDay(restingBPM: 51), count: 7)
            + Array(repeating: HealthDay(sleepMinutes: 480), count: 7)
        #expect(metrics.baselineDays == 7)
        #expect(metrics.readiness(goal: SleepGoal()) == .score(82))
        metrics.history += Array(repeating: HealthDay(), count: 8)
        #expect(metrics.baselineDays == 6)
        #expect(metrics.medianHRV(for: .watchSDNN) == nil)
    }

    @Test func hrvRequiresBothDeviceAndMethod() throws {
        var metrics = try #require(HealthDashboard.sample().measurements)
        let otherWatch = HRVKey(deviceID: "other", method: .sdnn)
        let otherMethod = HRVKey(deviceID: HRVKey.watchSDNN.deviceID, method: .rmssd)
        for index in metrics.history.indices {
            metrics.history[index].hrv[otherWatch] = 91
            metrics.history[index].hrv[otherMethod] = 35
        }
        #expect(metrics.medianHRV(for: otherWatch) == 91)
        #expect(metrics.medianHRV(for: otherMethod) == 35)
        #expect(metrics.medianHRV(for: .watchSDNN) == 58)
        metrics.selectedHRV = otherWatch
        metrics.today.hrv[otherWatch] = 60
        #expect(metrics.readiness(goal: SleepGoal()) == .unavailable("Missing HRV score"))
    }

    @Test func longerSessionWinsDespiteFewerStages() throws {
        let long = SleepRecord(id: "long", source: "Tracker", startMinute: 0, endMinute: 500,
                               minutes: 435, stageCount: 1, watch: false)
        let short = SleepRecord(id: "short", source: "Watch", startMinute: 10, endMinute: 490,
                                minutes: 450, stageCount: 4, watch: true)
        let entries = SleepEntry.grouped([short, long])
        #expect(entries.count == 1)
        #expect(entries.first?.primary.id == "long")
        #expect(entries.first?.originals.count == 2)
    }

    @Test func vaultRichnessDeterminesPrimaryAcrossWorkoutTypes() {
        let watch = UnifiedWorkout.Recording(id: "watch", source: "Watch", summary: "HR, energy",
                                             richness: 1, activeMinutes: 60, isWatch: true)
        let phone = UnifiedWorkout.Recording(id: "phone", source: "Phone", summary: "Duration",
                                             richness: 8, activeMinutes: 40)
        for title in ["Indoor Cycling", "Strength"] {
            var group = UnifiedWorkout(id: "pair", title: title, recordings: [watch, phone])
            group.merge()
            #expect(group.countedRecordings == [phone])
        }
    }

    @Test func ninetyCalendarDaysIncludeEndAndGapsAcrossDaylightSaving() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try #require(TimeZone(identifier: "America/Chicago"))
        let end = try #require(calendar.date(from: DateComponents(year: 2026, month: 4, day: 1)))
        let start = try #require(calendar.date(byAdding: .day, value: -89, to: end))
        let outside = try #require(calendar.date(byAdding: .day, value: -90, to: end))
        let repository = SyntheticVaultHealthRepository(calendar: calendar, records: [
            outside: HealthDay(steps: 123), start: HealthDay(steps: 0), end: HealthDay(steps: 900)
        ])
        let days = try repository.trends90(through: end.addingTimeInterval(3600))
        #expect(days.count == 90)
        #expect(Set(days.map(\.date)).count == 90)
        #expect(days.first?.date == start)
        #expect(days.first?.readings?.steps == 0)
        #expect(days.dropFirst().dropLast().allSatisfy { $0.readings == nil })
        #expect(days.last?.date == end)
        #expect(days.last?.readings?.steps == 900)
    }
}

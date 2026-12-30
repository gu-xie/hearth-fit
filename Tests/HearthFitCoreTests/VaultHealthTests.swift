import Foundation
import Testing
@testable import HearthFitCore

struct VaultHealthTests {
    @Test func vaultSuppliesFinalReadinessWithoutLocalRecalculation() throws {
        var metrics = try #require(HealthDashboard.sample().measurements)
        metrics.today.hrv[.watchSDNN] = 30
        metrics.today.restingBPM = 90
        #expect(metrics.readiness(goal: SleepGoal()) == .score(82))
        metrics.components = VaultReadinessComponents(hrvScores: [.watchSDNN: 50], restingScore: 50,
                                                      sleepScore: 50, finalScore: 73, sleepGoalMinutes: 480)
        #expect(metrics.readiness(goal: SleepGoal()) == .score(73))
        metrics.components.finalScore = nil
        #expect(metrics.readiness(goal: SleepGoal()) == .unavailable("Missing readiness score"))
        metrics.components.finalScore = 73
        metrics.components.hrvScores[.watchSDNN] = nil
        #expect(metrics.readiness(goal: SleepGoal()) == .unavailable("Missing HRV score"))
    }

    @Test func vaultReasonsOverrideOtherwiseCompleteReadings() throws {
        var state = HealthDashboard.sample()
        state.measurements?.components.missingReasons = [.sleep, .restingHeartRate]
        #expect(state.readinessReason == "Missing sleep · Missing resting heart rate")
        #expect(state.value(for: .readiness) == nil)
        #expect(state.readinessText == "—")
        #expect(state.value(for: .hrv) == "64 ms")
        #expect(!state.suggestLightDay)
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
        #expect(metrics.readiness(goal: SleepGoal()) == .unavailable("Not enough data · 6/7 nights"))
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

    @Test func minutesAsleepOutrankElapsedInterval() {
        let long = SleepRecord(id: "long", source: "Tracker", startMinute: 0, endMinute: 500,
                               minutes: 435, stageCount: 1, watch: false)
        let short = SleepRecord(id: "short", source: "Watch", startMinute: 10, endMinute: 490,
                                minutes: 450, stageCount: 4, watch: true)
        let entries = SleepEntry.grouped([short, long])
        #expect(entries.count == 1)
        #expect(entries.first?.primary.id == "short")
        #expect(entries.first?.originals.count == 2)
    }

    @Test func stagesThenMinutesAsleepThenDeviceBreakSleepTies() {
        func record(_ id: String, _ minutes: Int, _ stages: Int, watch: Bool = false) -> SleepRecord {
            SleepRecord(id: id, source: id, startMinute: 0, endMinute: 500,
                        minutes: minutes, stageCount: stages, watch: watch)
        }
        let staged = record("a", 435, 1)
        let unstaged = record("b", 480, 0, watch: true)
        let moreStages = record("c", 420, 4, watch: true)
        let tiedWatch = record("d", 435, 1, watch: true)
        let lateWatch = SleepRecord(id: "a", source: "Watch", startMinute: 10, endMinute: 500,
                                    minutes: 435, stageCount: 1, watch: true)
        var active = lateWatch
        active.isActiveWatch = true
        let finalTie = record("z", 435, 1, watch: true)
        for (winner, other) in [(staged, unstaged), (staged, moreStages), (tiedWatch, staged),
                                (active, tiedWatch), (tiedWatch, lateWatch), (tiedWatch, finalTie)] {
            #expect(SleepEntry.grouped([winner, other]).first?.primary.id == winner.id)
            #expect(SleepEntry.grouped([other, winner]).first?.primary.id == winner.id)
        }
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

extension VaultHealthTests {
    @Test func canonicalFeedDecodesScoresAndMissingReasons() throws {
        let json = """
        {"health_summary":{"date":"2028-01-10","readiness":{"status":"ready","score":86.5,
        "components":{"hrv_score":85.0,"rhr_score":85.0,"sleep_score":90.0},
        "inputs":{"hrv_device_id":"watch","hrv_method":"sdnn","sleep_goal_hours":8.0},
        "missing_reasons":[]}}}
        """
        var state = HealthDashboard.sample()
        try state.measurements?.applyCanonicalReadiness(Data(json.utf8), forDate: "2028-01-10")
        #expect(state.readinessText == "87")
        let missing = json.replacingOccurrences(of: "86.5", with: "null")
            .replacingOccurrences(of: "ready", with: "not_enough_data")
            .replacingOccurrences(of: "[]", with: #"["hrv_baseline_insufficient","rhr_missing"]"#)
        try state.measurements?.applyCanonicalReadiness(Data(missing.utf8), forDate: "2028-01-10")
        #expect(state.readinessText == "—")
        #expect(state.readinessReason == "Not enough HRV baseline data · Missing resting heart rate")
    }
}

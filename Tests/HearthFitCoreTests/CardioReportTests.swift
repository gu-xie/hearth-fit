import Foundation
import Testing
@testable import HearthFitCore

struct CardioReportTests {
    let start = Date(timeIntervalSince1970: 1_780_000_000)

    func workout(_ source: String, ride: Bool = false, distance: Double = 5) -> HealthWorkout {
        HealthWorkout(id: UUID(), title: ride ? "Indoor ride" : "Running", activity: ride ? .ride : .run,
                      source: source, startedAt: start, endedAt: start.addingTimeInterval(2700), duration: 2700,
                      distanceMeters: 1609.344 * distance, kilocalories: nil)
    }

    @Test(arguments: ["outdoor", "indoor", "missing-hr", "duplicate", "long", "offline", "calories-fallback", "route-off"])
    func report(state: String) throws {
        let w = workout("Fitbit", ride: state == "indoor", distance: state == "long" ? 26 : 5)
        var data = CardioWorkoutSamples()
        if state != "missing-hr" {
            data.heartRateSamples = (0..<45).map { HeartRateSample(timestamp: start.addingTimeInterval(Double($0 * 60)), bpm: 125) }
        }
        data.distanceSamples = [.init(start: start, end: w.endedAt, meters: try #require(w.distanceMeters))]
        if state == "route-off" { data.routeAvailability = .requiresForegroundConsent }
        if state == "calories-fallback" {
            data.activeCaloriesTotalKcal = 40
            data.totalCaloriesTotalKcal = 615
        }
        let result = CardioReport(w, data: data, settings: HealthSettings(), profile: nil,
            timeline: TodayTimelineBuilder.build(now: w.endedAt), duplicate: state == "duplicate" ? workout("Peloton") : nil,
            choice: nil, offline: state == "offline" ? w.endedAt : nil, week:
                WeekActivitySummary(at: start, now: w.endedAt, sessions: [], imports: [w], nextSplit: .legs))
        let json = String(decoding: try JSONEncoder().encode(result), as: UTF8.self)
        #expect(!json.contains(w.id.uuidString))
        #expect(result.defaultRpe == nil)
        #expect(result.isIndoor == (state == "indoor"))
        #expect(result.isRide == result.isIndoor)
        #expect(result.samples.isEmpty == (state == "missing-hr"))
        #expect(result.zones.count == (state == "missing-hr" ? 0 : 5))
        #expect(result.splits["mi"]?.count == (state == "long" ? 26 : 5))
        #expect(result.splits["km"]?.count != result.splits["mi"]?.count)
        #expect((result.id == "offline") == (state == "offline"))
        #expect((result.routeMode == "route-off") == (state == "route-off"))
        #expect((result.duplicateSource == "Peloton") == (state == "duplicate"))
        #expect(result.calories?.value == (state == "calories-fallback" ? 615 : nil))
        if state == "calories-fallback" { #expect(result.calories?.fallbackApplied == true) }
    }

    @Test func tomorrowMatchesWeekForTheSameHistoryAndReadings() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try #require(TimeZone(secondsFromGMT: 0))
        let w = workout("Fitbit")
        let today = calendar.startOfDay(for: start)
        let previous = today.addingTimeInterval(-86400)
        let earlier = today.addingTimeInterval(-172800)
        // Keep the workout and its load fixed while Week changes its prediction.
        let scenarios: [([Date: WeekDayReadings], WeekActivity?)] = [
            ([:], nil),
            ([today: .init(recovery: 39)], .rest),
            ([earlier: .init(steps: 5000), previous: .init(steps: 5000)], .cardio),
            ([earlier: .init(steps: 0), previous: .init(steps: 0)], .legs)
        ]
        for (readings, expected) in scenarios {
            let week = WeekActivitySummary(at: today, now: w.endedAt, sessions: [], imports: [w],
                                           readings: readings, nextSplit: .legs, calendar: calendar)
            #expect(week.suggestion == expected)
            let detail = CardioReport(w, data: .init(), settings: .init(), profile: nil,
                timeline: TodayTimelineBuilder.build(now: w.endedAt), duplicate: nil, choice: nil,
                offline: nil, week: week)
            let json = try JSONSerialization.jsonObject(with: JSONEncoder().encode(detail)) as? [String: Any]
            #expect(json?["weekSuggestion"] as? String == week.suggestion?.rawValue)
        }
    }

    @MainActor @Test func choicesAndDeleteAreReversible() throws {
        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = WorkoutStore(file: LocalLog(url: dir.appending(path: "log.json")))
        #expect(store.save { $0.health = HealthSettings(importWorkouts: true) })
        let a = workout("Fitbit"), b = workout("Peloton")
        let health = store.health
        health.seedStoredWorkouts([a,b])
        for choice: ImportDecision.Choice in [.both, .first, .second, .linked] {
            #expect(health.decide(a, peer: b, choice: choice, store: store))
            #expect(health.workouts.count == (choice == .both ? 2 : 1))
            #expect(health.workouts.contains(choice == .second ? b : a))
            if choice == .linked {
                #expect(health.editWorkout(a.id, edits: .init(title: "Morning run"), in: store))
                #expect(health.editWorkout(a.id, edits: nil, in: store))
            }
            #expect(health.reportPair(a, store: store).1 == choice)
            #expect(health.decide(a, peer: b, store: store))
            #expect(health.workouts.count == 2)
        }
        #expect(health.decide(a, deleted: true, store: store))
        #expect(health.workouts == [b])
        #expect(health.decide(a, deleted: false, store: store))
        #expect(health.workouts.count == 2)
        #expect(!workout("com.unknown.app").reportSource.contains("."))
    }
}

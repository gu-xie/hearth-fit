import Foundation
import Testing
@testable import HearthFitCore

struct HealthDashboardTests {
    @Test func availability() {
        var dashboard = HealthDashboard()
        #expect(dashboard.status == .empty)
        #expect(HealthDashboard.Metric.allCases.allSatisfy { dashboard.value(for: $0) == nil })
        dashboard = .sample(days: 6)
        dashboard.measurements?.today.steps = 0
        #expect(dashboard.status == .buildingBaseline(days: 6))
        #expect(dashboard.value(for: .readiness) == nil)
        #expect(dashboard.value(for: .activity) == "0 steps")
        dashboard = .sample(days: 7, offline: true)
        #expect(dashboard.status == .ready)
        #expect(dashboard.value(for: .readiness) == "82")
        dashboard.hasPermission = false
        #expect(dashboard.value(for: .activity) == nil)
        #expect(dashboard.strain == nil)
        #expect(dashboard.readinessReason != nil)
    }

    @Test func missingInputsNeverProducePartialScores() {
        let sample = HealthDashboard.sample()
        for missing in 0..<7 {
            var state = sample
            switch missing {
            case 0: state.measurements?.today.sleepMinutes = nil
            case 1: state.measurements?.today.hrv[.watchSDNN] = nil
            case 2: state.measurements?.today.restingBPM = nil
            case 3: state.measurements?.components.hrvScores[.watchSDNN] = nil
            case 4: state.measurements?.components.restingScore = nil
            case 5: state.measurements?.components.sleepScore = nil
            default: state.measurements?.components.finalScore = nil
            }
            state.goal = SleepGoal(minutes: 390)
            #expect(state.value(for: .readiness) == nil)
            #expect(state.readinessReason != nil)
            #expect(!state.suggestLightDay)
        }
    }

    @Test func globalGoalAndMethods() {
        var state = HealthDashboard.sample()
        #expect(state.goal.minutes == 480)
        #expect(state.measurements?.medianHRV(for: .watchSDNN) == 58)
        #expect(state.measurements?.medianHRV(for: .trackerRMSSD) == 66)
        #expect(state.sleepEntries.count == 2)
        #expect(state.sleepEntries.first?.originals.count == 2)
        #expect(state.sleepEntries.first?.primary.id == "night")
        #expect(state.sleepEntries.last?.primary.minutes == 28)
        #expect(state.value(for: .sleep) == "7h 42m")
        state.goal = SleepGoal(minutes: 600)
        #expect(state.value(for: .readiness) == nil)
        #expect(state.readinessReason?.contains("sleep goal") == true)
        state.measurements?.components.sleepGoalMinutes = 600
        state.measurements?.components.finalScore = 76
        #expect(state.readiness == .score(76))
        state.measurements?.selectedHRV = .trackerRMSSD
        #expect(state.value(for: .hrv) == "71 ms")
        #expect(state.readinessReason != nil)
        #expect(HealthDashboard.sample(low: true).readiness == .score(41))
        var low = HealthDashboard.sample(low: true)
        #expect(low.suggestLightDay)
        low.previewLighter()
        #expect(low.lighterPreview)
        low.keepPlanned()
        #expect(!low.suggestLightDay && !low.lighterPreview)
        #expect(low.value(for: .strain) == "87.5")
    }

    @Test func rawLoadCountsOnlyCanonicalWorkouts() {
        var state = HealthDashboard.sample()
        #expect(state.strainAverage == 84)
        #expect(state.strain == 91.42)
        #expect(state.contributors.count == 2)
        #expect(state.contributors.first?.reviewLabel == "Effort 5/10 (default) · Add review")
        state.review("ride", effort: 11)
        #expect(state.strain == 91.42)
        state.review("ride", effort: 8)
        #expect(state.strain == 109.42)
        state.workouts[1].pickPrimary("phone")
        #expect(state.strain == 109.42)
        state.workouts[1].split()
        #expect(state.contributors.count == 3)
        state.workouts[1].undo()
        #expect(state.strain == 109.42)
        state.measurements?.history.append(HealthDay())
        #expect(state.strainAverage == nil)
        state.measurements?.today.steps = nil
        #expect(state.strain == nil)
    }

    @Test func sourceFallbackIsAttributed() {
        var state = HealthDashboard.sample()
        var primary = state.workouts[0].countedRecordings[0]
        primary.activeMinutes = nil
        state.workouts[0] = state.workouts[0].refreshed(with: [primary])
        #expect(state.contributors.first?.minutesSource == "Hearth Fit")
        #expect(state.value(for: .strain) == "91.4")
        state.workouts[0].split()
        #expect(state.strain == nil)
    }

    @Test func conflictBannerFollowsUndo() {
        var dashboard = HealthDashboard(workouts: [.conflictFixture])
        #expect(dashboard.conflictCount == 1)
        #expect(dashboard.contributors.count == 2)
        dashboard.workouts[0].resolveConflict(useLocal: true)
        #expect(dashboard.conflictCount == 0)
        #expect(dashboard.contributors.count == 1)
        dashboard.workouts[0].undo()
        #expect(dashboard.conflictCount == 1)
    }

    @Test func reviewAndUndo() {
        var workout = UnifiedWorkout(id: "ride", title: "Indoor ride", recordings: [
            .init(id: "bike", source: "Bike", summary: "44 min", richness: 88),
            .init(id: "watch", source: "Watch", summary: "45 min", richness: 94)
        ])
        var dashboard = HealthDashboard(workouts: [workout])
        #expect(dashboard.pendingCount == 1)
        dashboard.workouts[0].merge()
        #expect(dashboard.pendingCount == 0)
        dashboard.workouts[0].undo()
        #expect(dashboard.pendingCount == 1)
        dashboard.hasPermission = false
        #expect(dashboard.pendingCount == 0)
        workout.keepSeparate()
        #expect(workout.decision == .separate)
        workout.undo()
        workout.merge()
        #expect(workout.decision == .merged(primary: "watch"))
        workout.pickPrimary("unknown")
        workout.pickPrimary("bike")
        workout.split()
        #expect(workout.decision == .separate)
        workout.undo()
        #expect(workout.decision == .merged(primary: "bike"))
        workout.undo()
        #expect(workout.decision == .merged(primary: "watch"))
        workout.undo()
        #expect(workout.decision == .pending)
        #expect(!workout.canUndo)
    }
}


@Test func reloadHealthDecisionsFromDisk() throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = folder.appendingPathComponent("decisions.json")
    let store = HealthDecisionStore(file: file)
    #expect(try store.load().goal.minutes == 480)
    var state = HealthDashboard.sample()
    state.goal = SleepGoal(minutes: 510)
    state.review("ride", effort: 9)
    state.workouts[1].pickPrimary("phone")
    state.workouts.append(.conflictFixture)
    try store.save(state)
    var restored = try HealthDecisionStore(file: file).load()
    #expect(restored.measurements == nil)
    #expect(restored.goal.minutes == 510)
    #expect(restored.contributors[1].effort == 9)
    #expect(restored.workouts[1].decision == .merged(primary: "phone"))
    #expect(restored.conflictCount == 1)
    restored.workouts[2].resolveConflict(useLocal: false)
    try store.save(restored)
    var resolved = try HealthDecisionStore(file: file).load()
    #expect(resolved.workouts[2].decision == .separate)
    resolved.workouts[2].undo()
    #expect(resolved.conflictCount == 1)
}

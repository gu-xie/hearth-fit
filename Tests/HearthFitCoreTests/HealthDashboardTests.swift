import Testing
@testable import HearthFitCore

struct HealthDashboardTests {
    @Test func availability() {
        var dashboard = HealthDashboard()
        #expect(dashboard.status == .empty)
        #expect(HealthDashboard.Metric.allCases.allSatisfy { dashboard.value(for: $0) == nil })
        dashboard.baselineDays = 6
        dashboard.readings = [.readiness: "82", .activity: "0 steps"]
        #expect(dashboard.status == .buildingBaseline(days: 6))
        #expect(dashboard.value(for: .readiness) == nil)
        #expect(dashboard.value(for: .activity) == "0 steps")
        dashboard.baselineDays = 7
        dashboard.offline = true
        #expect(dashboard.status == .ready)
        #expect(dashboard.value(for: .readiness) == "82")
        dashboard.hasPermission = false
        #expect(dashboard.status == .missingPermission)
        #expect(dashboard.value(for: .activity) == nil)
    }

    @Test func reviewAndUndo() {
        var workout = UnifiedWorkout(id: "ride", title: "Indoor ride", recordings: [
            .init(id: "bike", source: "Bike", summary: "44 min", richness: 88),
            .init(id: "watch", source: "Watch", summary: "45 min", richness: 94)
        ])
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

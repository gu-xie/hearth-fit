import Foundation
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
        #expect(workout.manualPrimaryOverride)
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

    @Test func defaultLaunchStartsEmptyAndFixturesCoverAllEightStates() {
        let emptyDefault = HealthDashboard()
        #expect(emptyDefault.status == .empty)
        #expect(emptyDefault.readiness.score == nil)
        #expect(emptyDefault.strain == nil)
        #expect(emptyDefault.workouts.isEmpty)
        #expect(emptyDefault.sleepGoalMinutes == 480)

        for state in HealthDemoState.allCases {
            let dash = HealthDashboard.fixture(state)
            #expect(dash.demoState == state)
            switch state {
            case .normal:
                #expect(dash.status == .ready)
                #expect(dash.readiness.score == 82)
                #expect(dash.strain == 91.4)
                #expect(dash.strengthLoad == 52.0)
                #expect(dash.cardioLoad == 30.0)
                #expect(dash.stepsLoad == 9.4)
                #expect(dash.strainAverage == 84.0)
                #expect(dash.sleep.naps.count == 1)
                #expect(dash.vitals.hrvSDNN == 64)
                #expect(dash.vitals.hrvRMSSD == 71)
            case .low:
                #expect(dash.readiness.score == 41)
                #expect(dash.readiness.tone == .low)
                #expect(dash.suggestLightDay)
                #expect(dash.strain == 41.5)
            case .triage:
                #expect(dash.pendingCount == 2)
                #expect(dash.badgeCount == 2)
                #expect(!dash.hasConflict)
            case .building:
                #expect(dash.status == .buildingBaseline(days: 5))
                #expect(dash.readiness.score == nil)
                #expect(dash.vitals.hrvSDNN == 61)
                #expect(dash.vitals.rhrBPM == 52)
                #expect(dash.sleep.mainDurationText == "7h 30m")
                #expect(dash.strain == 56.1)
                #expect(dash.strainAverage == nil)
            case .permission:
                #expect(dash.status == .missingPermission)
                #expect(dash.readiness.score == nil)
                #expect(dash.sleep.mainMinutes == nil)
                #expect(dash.vitals.hrvSDNN == nil)
                #expect(dash.vitals.rhrBPM == 52)
                #expect(dash.strain == 91.4)
            case .offline:
                #expect(dash.offline)
                #expect(dash.readiness.score == 82)
            case .empty:
                #expect(dash.status == .empty)
                #expect(dash.readiness.score == nil)
                #expect(dash.strain == nil)
            case .conflict:
                #expect(dash.hasConflict)
                #expect(dash.conflictCount == 1)
                #expect(dash.badgeCount == 1)
            }
        }
    }

    @Test func noPartialReadinessScoringWhenAnyInputMissing() {
        var dash = HealthDashboard.fixture(.normal)
        #expect(dash.readiness.score == 82)

        dash.vitals.hrvSDNN = nil
        #expect(dash.readiness.score == nil)
        #expect(dash.readiness.rhrText == "51 bpm")
        #expect(dash.readiness.sleepText == "7h 42m")

        dash = HealthDashboard.fixture(.normal)
        dash.vitals.rhrBPM = nil
        #expect(dash.readiness.score == nil)

        dash = HealthDashboard.fixture(.normal)
        dash.sleep.mainMinutes = nil
        #expect(dash.readiness.score == nil)
    }

    @Test func singleGlobalSleepGoalAndLiveEffortReviewWithUndo() {
        var dash = HealthDashboard.fixture(.normal)
        #expect(dash.sleepGoalMinutes == 480)
        dash.setSleepGoal(minutes: 450)
        #expect(dash.sleepGoalMinutes == 450)
        #expect(dash.sleepGoalFormatted == "7.5h")
        dash.setSleepGoal(minutes: 999)
        #expect(dash.sleepGoalMinutes == 600)
        dash.setSleepGoal(minutes: 100)
        #expect(dash.sleepGoalMinutes == 360)
        dash.resetSleepGoal()
        #expect(dash.sleepGoalMinutes == 480)

        #expect(dash.contributors[0].reviewLabel == "Effort 5/10 (default) · Add review")
        #expect(dash.strain == 91.4)

        dash.review("push", effort: 8)
        // 52 * 8 / 5 = 83.2 + 30.0 + 9.4 = 122.6
        #expect(dash.strengthLoad == 83.2)
        #expect(dash.strain == 122.6)
        #expect(dash.canUndoEffort)

        dash.undoEffort()
        #expect(dash.strengthLoad == 52.0)
        #expect(dash.strain == 91.4)
        #expect(!dash.canUndoEffort)
    }

    @Test func offlineConflictResolutionPreservesDecisionsAndSupportsUndo() {
        var dash = HealthDashboard.fixture(.conflict)
        guard let idx = dash.workouts.firstIndex(where: \.isConflict) else {
            Issue.record("Expected conflict workout in conflict fixture")
            return
        }
        #expect(dash.hasConflict)
        dash.workouts[idx].resolveConflict(useLocal: true)
        #expect(!dash.hasConflict)
        if case .merged(let primary) = dash.workouts[idx].decision {
            #expect(primary == "c1-peloton")
        } else {
            Issue.record("Expected local iPhone Merge choice")
        }

        dash.workouts[idx].undo()
        #expect(dash.hasConflict)

        dash.workouts[idx].resolveConflict(useLocal: false)
        #expect(dash.workouts[idx].decision == .separate)
    }

    @Test func vaultTrendsRepositoryProvidesSeparateSDNNAndRMSSDAcrossWindows() {
        let emptyRepo = EmptyHealthTrendsRepository()
        for window in TrendWindow.allCases {
            #expect(emptyRepo.trends(for: window) == nil)
        }

        let syntheticRepo = SyntheticVaultTrendsRepository()
        for window in TrendWindow.allCases {
            let bundle = syntheticRepo.trends(for: window)
            #expect(bundle != nil)
            #expect(bundle?.window == window)
            #expect(bundle?.hrvSDNN.metric == .hrvSDNN)
            #expect(bundle?.hrvRMSSD.metric == .hrvRMSSD)
            #expect(bundle?.hrvSDNN.values != bundle?.hrvRMSSD.values)
            #expect(bundle?.hrvSDNN.median28d != bundle?.hrvRMSSD.median28d)
        }
    }

    @MainActor
    @Test func lighterPlanSwapGuardsAndOneTapUndo() throws {
        let url = FileManager.default.temporaryDirectory
            .appending(path: "hearth-health-v2-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: url) }

        let store = WorkoutStore(file: LocalLog(url: url))
        var setup = TrainingSetup(log: store.log)
        setup.days = 3
        setup.minutes = 45
        setup.gym = Gym(name: "Home Rack", equipment: Set(Equipment.allCases), unit: .lb)
        #expect(store.finishSetup(setup))

        let originalSplit = store.split
        let originalExercises = store.exercises
        #expect(originalSplit != .light)
        #expect(store.canApplyLighterPlanFromHealth)

        // Swapping to lighter plan updates Today and provides 1-tap undo.
        #expect(store.applyLighterPlanFromHealth())
        #expect(store.split == .light)
        #expect(store.lineupChangeLabel == "Switched to lighter plan")
        #expect(!store.canApplyLighterPlanFromHealth)

        store.undoLineupChange()
        #expect(store.split == originalSplit)
        #expect(store.exercises == originalExercises)
        #expect(store.lineupChangeLabel == nil)
        #expect(store.canApplyLighterPlanFromHealth)

        // Manual day selection must block automatic/one-tap Health swap.
        store.switchTo(.pull)
        #expect(!store.canApplyLighterPlanFromHealth)
        #expect(!store.applyLighterPlanFromHealth())
        #expect(store.split == .pull)

        // Customized draft (pinned lift) must block swap.
        store.resumeRotation()
        #expect(store.canApplyLighterPlanFromHealth)
        if let first = store.exercises.first {
            store.toggleHold(first)
        }
        #expect(!store.canApplyLighterPlanFromHealth)
        #expect(!store.applyLighterPlanFromHealth())

        // Active workout must block swap.
        store.resumeRotation()
        store.start()
        #expect(store.log.active != nil)
        #expect(!store.canApplyLighterPlanFromHealth)
        #expect(!store.applyLighterPlanFromHealth())
    }
}

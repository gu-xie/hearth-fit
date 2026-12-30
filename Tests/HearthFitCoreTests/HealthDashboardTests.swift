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

        #if DEBUG
        let syntheticRepo = SyntheticVaultTrendsRepository()
        for window in TrendWindow.allCases {
            let bundle = syntheticRepo.trends(for: window)
            #expect(bundle != nil)
            #expect(bundle?.window == window)
            #expect(bundle?.hrvSDNN?.metric == .hrvSDNN)
            #expect(bundle?.hrvRMSSD?.metric == .hrvRMSSD)
            #expect(bundle?.hrvSDNN?.values != bundle?.hrvRMSSD?.values)
            #expect(bundle?.hrvSDNN?.median28d != bundle?.hrvRMSSD?.median28d)
        }
        #endif
    }

    // MARK: - Correctness Fix 1: No hardcoded/fake baselines & hide Why? when nothing to explain

    @Test func noFakeBaselinesAndHideWhyWhenNothingToExplain() {
        // Readiness with all 3 inputs present but NO 28d baseline must NOT fabricate 76 / 68–84.
        let noBaselineDash = HealthDashboard(
            hasPermission: true,
            baselineDays: 10,
            baseReadinessScore: 78,
            readinessMedian28d: nil,
            readinessIQRLow: nil,
            readinessIQRHigh: nil,
            sleep: .init(mainMinutes: 450),
            vitals: .init(hrvSDNN: 60, rhrBPM: 52)
        )
        #expect(noBaselineDash.readiness.score == 78)
        #expect(noBaselineDash.readiness.median28d == nil)
        #expect(noBaselineDash.readiness.iqrLow == nil)
        #expect(noBaselineDash.readiness.iqrHigh == nil)
        #expect(!noBaselineDash.readiness.deltaLabel.contains("76"))
        #expect(!noBaselineDash.readiness.deltaLabel.contains("68"))
        #expect(!noBaselineDash.readiness.deltaLabel.contains("84"))

        // Empty dashboard: nothing to explain, no baselines, clear reasons.
        let empty = HealthDashboard()
        for topic in [HealthDashboard.WhyTopic.readiness, .sleep, .strain, .hrv, .rhr] {
            #expect(!empty.canExplain(topic))
        }
        #expect(empty.vitals.hrvSDNN == nil)
        #expect(empty.vitals.hrvSDNNMedian == nil)
        #expect(empty.vitals.hrvSDNNIQR == nil)
        #expect(empty.vitals.hrvRMSSD == nil)
        #expect(empty.vitals.hrvRMSSDMedian == nil)
        #expect(empty.vitals.rhrBPM == nil)
        #expect(empty.vitals.rhrMedian == nil)
        #expect(!empty.hrvSDNNUnavailableReason.isEmpty)
        #expect(!empty.hrvRMSSDUnavailableReason.isEmpty)
        #expect(!empty.rhrUnavailableReason.isEmpty)

        #if DEBUG
        // Building baseline: readiness cannot be explained, while present sleep/strain/hrv/rhr can.
        let building = HealthDashboard.fixture(.building)
        #expect(!building.canExplain(.readiness))
        #expect(building.canExplain(.sleep))
        #expect(building.canExplain(.strain))
        #expect(building.canExplain(.hrv))
        #expect(building.canExplain(.rhr))

        // Permission off: readiness, sleep, HRV have no data/baselines and cannot be explained; RHR & strain can.
        let permission = HealthDashboard.fixture(.permission)
        #expect(!permission.canExplain(.readiness))
        #expect(!permission.canExplain(.sleep))
        #expect(!permission.canExplain(.hrv))
        #expect(permission.vitals.hrvSDNNMedian == nil)
        #expect(permission.vitals.hrvSDNNIQR == nil)
        #expect(permission.vitals.hrvRMSSDMedian == nil)
        #expect(permission.vitals.hrvRMSSDIQR == nil)
        #expect(permission.canExplain(.rhr))
        #expect(permission.canExplain(.strain))
        #endif
    }

    // MARK: - Correctness Fix 2: Zero hardcoded source or collapse claims without canonical data

    @Test func emptyAndPartialCanonicalDataEmitNoHardcodedSourceOrCollapseClaims() {
        let forbidden = [
            "Ultra 3",
            "Apple Watch",
            "Fitbit",
            "Peloton",
            "Pixel",
            "Watch-first",
            "collapsed"
        ]

        func assertNoForbiddenStrings(in texts: [String], context: String) {
            for text in texts {
                for term in forbidden {
                    #expect(
                        !text.localizedCaseInsensitiveContains(term),
                        "Unexpected '\(term)' in \(context): \(text)"
                    )
                }
            }
        }

        // Case A: Completely empty default dashboard
        let empty = HealthDashboard()
        var emptyTexts = [empty.syncChipLabel]
            + empty.morningBriefLines.map(\.text)
            + [empty.hrvSDNNUnavailableReason, empty.hrvRMSSDUnavailableReason, empty.rhrUnavailableReason]
        for topic in [HealthDashboard.WhyTopic.readiness, .sleep, .strain, .hrv, .rhr] {
            let why = empty.whyBreakdown(for: topic)
            emptyTexts.append(why.title)
            emptyTexts.append(why.subtitle)
            emptyTexts.append(contentsOf: why.rows.flatMap { [$0.title, $0.detail, $0.value] })
        }
        assertNoForbiddenStrings(in: emptyTexts, context: "empty dashboard")

        // Case B: Partial canonical data with NO device/source metadata and NO collapsed sleep
        let partial = HealthDashboard(
            hasPermission: true,
            baselineDays: 14,
            baseReadinessScore: 79,
            sleep: .init(mainMinutes: 430, efficiencyPercent: 91, inBedText: "7h 50m"),
            activity: .init(steps: 6400),
            vitals: .init(hrvSDNN: 56, rhrBPM: 54)
        )
        #expect(partial.sleep.timelineSummary == "7h 10m")
        var partialTexts = [partial.syncChipLabel, partial.sleep.timelineSummary ?? ""]
            + partial.morningBriefLines.map(\.text)
        for topic in [HealthDashboard.WhyTopic.readiness, .sleep, .strain, .hrv, .rhr] {
            let why = partial.whyBreakdown(for: topic)
            partialTexts.append(why.title)
            partialTexts.append(why.subtitle)
            partialTexts.append(contentsOf: why.rows.flatMap { [$0.title, $0.detail, $0.value] })
        }
        assertNoForbiddenStrings(in: partialTexts, context: "partial canonical dashboard")

        // Case C: Canonical source present without overlap must name source but never claim collapsed
        let singleSourceSleep = HealthDashboard.SleepSnapshot(
            mainMinutes: 420,
            primarySource: "Ring Sensor"
        )
        #expect(singleSourceSleep.timelineSummary == "7h 00m · Ring Sensor")
        #expect(!(singleSourceSleep.timelineSummary ?? "").localizedCaseInsensitiveContains("collapsed"))
    }

    // MARK: - Correctness Fix 3: Strict §10.4 richness score parity with vault/crates/dedupe/src/richness.rs

    @Test func richnessScoringMatchesSection104ComponentsOnly() {
        // Exact §10.4 weights from vault/crates/dedupe/src/richness.rs
        let expectedWeights: [UnifiedWorkout.RichnessComponent: Int] = [
            .hearthFitSets: 5,
            .gpsRoute: 4,
            .hrSeries: 3,
            .distance: 2,
            .hrSummary: 1,
            .activeEnergy: 1,
            .extras: 1
        ]
        #expect(Set(UnifiedWorkout.RichnessComponent.allCases) == Set(expectedWeights.keys))
        for (component, pts) in expectedWeights {
            #expect(component.points == pts)
        }

        // §10.4 invariant: hr_summary_pts is 0 when hr_series_pts > 0
        let bothHR = UnifiedWorkout.RichnessBreakdown(components: [.hrSeries, .hrSummary, .activeEnergy])
        #expect(bothHR.components == [.hrSeries, .activeEnergy])
        #expect(bothHR.total == 4)

        // All fixture workouts must use strictly §10.4 RichnessBreakdown with zero invented tags
        #if DEBUG
        let forbiddenTags = ["Duration +", "Core tag", "Cadence +"]
        for state in HealthDemoState.allCases {
            let dash = HealthDashboard.fixture(state)
            for workout in dash.workouts {
                for rec in workout.recordings {
                    guard let breakdown = rec.richnessBreakdown else {
                        Issue.record("Missing §10.4 RichnessBreakdown for \(state).\(workout.id).\(rec.id)")
                        continue
                    }
                    #expect(rec.richness == breakdown.total)
                    #expect(rec.scoreBreakdown == breakdown.formatted)
                    for tag in forbiddenTags {
                        #expect(!rec.scoreBreakdown.localizedCaseInsensitiveContains(tag))
                    }
                }
                for tag in forbiddenTags {
                    #expect(!workout.richnessDisclosure.localizedCaseInsensitiveContains(tag))
                }
            }
        }
        #endif
    }

    // MARK: - Correctness Fix 4: Production default starts empty (never Vault synced or synthetic)

    @Test func productionDefaultStartsEmptyWithoutVaultSyncedOrFixtures() {
        var prod = HealthDashboard()
        #expect(prod.status == .empty)
        #expect(prod.syncChipLabel == "Not linked")
        #expect(prod.syncChipLabel != "Vault synced")
        #expect(prod.lastSyncedText == nil)
        #expect(prod.workouts.isEmpty)
        #expect(prod.contributors.isEmpty)
        #expect(prod.readiness.score == nil)
        #expect(prod.strain == nil)

        // Granting permission on a non-demo dashboard must stay empty, never inject fixtures or "Vault synced"
        prod.hasPermission = false
        prod.grantPermissionPreview()
        #expect(prod.hasPermission)
        #expect(prod.status == .empty)
        #expect(prod.syncChipLabel == "Not linked")
        #expect(prod.workouts.isEmpty)
        #expect(prod.readiness.score == nil)

        let repo = EmptyHealthTrendsRepository()
        for window in TrendWindow.allCases {
            #expect(repo.trends(for: window) == nil)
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

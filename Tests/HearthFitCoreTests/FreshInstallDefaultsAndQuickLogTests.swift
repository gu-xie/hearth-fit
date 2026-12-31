import Foundation
import Testing
@testable import HearthFitCore

@Suite("Onboarding v2 Fresh Install Defaults & Bodyweight Quick Log (#84)")
struct FreshInstallDefaultsAndQuickLogTests {

    @MainActor
    @Test("Fresh install defaults to Full gym, 30 min, balanced goal, never invents weights, and offers a bodyweight first quick log")
    func freshInstallDefaultsAndBodyweightQuickLog() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let store = WorkoutStore(file: LocalLog(url: dir.appendingPathComponent("log.json")))
        #expect(store.log.selectedGymID == nil)

        #expect(store.applyFreshInstallDefaults())

        // Spec §7.1 & §9 criterion 3 & §15 decision 2:
        // Full gym, 30 minutes, balanced goal, default split, untouched-defaults marker.
        let gym = try #require(store.log.gym)
        #expect(gym.name == "Full gym")
        #expect(gym.equipment == Set(Equipment.allCases))
        #expect(store.log.minutes == 30)
        #expect(store.log.effectiveGoal == .balanced)
        #expect(store.log.defaultSplit == .full)
        #expect(store.log.hasUntouchedDefaults)

        // Never invents lifting weights for weighted lifts on a fresh install.
        #expect(!store.exercises.isEmpty)
        let weightedInDraft = store.exercises.filter { gym.range(for: $0) != nil }
        #expect(!weightedInDraft.isEmpty)
        for lift in weightedInDraft {
            #expect(store.proposedLoad(for: lift) == nil)
        }
        #expect(store.needsWeights)

        // Spec §9 criterion 5 & §15 decision 2:
        // First quick log candidate is a bodyweight movement with load == 0.
        let candidate = try #require(store.quickLogCandidate)
        #expect(candidate.isBodyweight)
        #expect(candidate.exercise.gear.isEmpty)
        #expect(gym.range(for: candidate.exercise) == nil)
        #expect(candidate.load == 0)
        #expect(candidate.reps > 0)
        #expect(!candidate.isFromActiveSession)

        // Logging the first quick set succeeds atomically and preserves `hasUntouchedDefaults`
        // so later vault enrollment uploads the workout without overwriting vault settings.
        #expect(store.quickLogSet())
        let active = try #require(store.log.active)
        #expect(active.completed.count == 1)
        #expect(active.completed[0].exercise == candidate.exercise)
        #expect(active.completed[0].actual.load == 0)
        #expect(active.completed[0].actual.reps == candidate.reps)
        #expect(store.log.hasUntouchedDefaults)

        // Next quick-log candidate continues from the active session.
        let nextCandidate = try #require(store.quickLogCandidate)
        #expect(nextCandidate.isFromActiveSession)
        #expect(nextCandidate.exercise == candidate.exercise)
    }

    @MainActor
    @Test("When all lifts in Today's draft have real user-confirmed weights, quick log uses the prefilled weighted set")
    func prefilledWeightedQuickLogUsesRealUserWeights() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let store = WorkoutStore(file: LocalLog(url: dir.appendingPathComponent("log.json")))
        #expect(store.applyFreshInstallDefaults())
        let gym = try #require(store.log.gym)

        var chosenWeights: [Exercise: Double] = [:]
        for lift in store.exercises {
            if let range = gym.range(for: lift) {
                chosenWeights[lift] = range.load(at: 4)
            }
        }
        store.useWeights(chosenWeights)
        #expect(!store.needsWeights)

        let candidate = try #require(store.quickLogCandidate)
        let firstLift = try #require(store.exercises.first)
        #expect(candidate.exercise == firstLift)
        if let expected = chosenWeights[firstLift] {
            #expect(!candidate.isBodyweight)
            #expect(candidate.load > 0)
            #expect(candidate.load <= expected)
        }
        #expect(store.quickLogSet())
        let active = try #require(store.log.active)
        #expect(active.completed.count == 1)
        #expect(active.completed[0].exercise == candidate.exercise)
        #expect(active.completed[0].actual.load == candidate.load)
    }
}

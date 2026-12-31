import Foundation
import Testing
@testable import HearthFitCore

struct WorkoutTriageTests {
    private let local = UnifiedWorkout.Recording(id: "app", source: "Hearth Fit", summary: "52 min",
                                                richness: 5, activeMinutes: 52)
    private let watch = UnifiedWorkout.Recording(id: "watch", source: "Watch", summary: "51 min",
                                                richness: 5, activeMinutes: 51, isWatch: true)

    @Test func stablePriority() {
        var active = watch
        active.isActiveWatch = true
        var early = watch
        early.start = Date(timeIntervalSinceReferenceDate: 300)
        var later = watch
        later.start = Date(timeIntervalSinceReferenceDate: 600)
        var bike = local
        bike.richness = 6
        let tracker = UnifiedWorkout.Recording(id: "tracker", source: "Tracker", summary: "50 min",
                                               richness: 5, isWatch: true)
        for (winner, other) in [(bike, active), (watch, local), (active, early), (early, later), (tracker, watch)] {
            #expect(winner.outranks(other))
            #expect(!other.outranks(winner))
        }
        for sources in [[local, watch], [watch, local]] {
            var workout = UnifiedWorkout(id: "push", title: "Push A", recordings: sources)
            workout.merge()
            #expect(workout.countedRecordings == [watch])
        }
    }

    @Test func manualChoiceSurvivesReloadAndPartialRefresh() throws {
        var workout = UnifiedWorkout(id: "push", title: "Push A", recordings: [local, watch, local])
        workout.merge()
        workout.pickPrimary(local.id)
        let data = try JSONEncoder().encode(workout)
        var updatedWatch = watch
        updatedWatch.richness = 9
        var restored = try JSONDecoder().decode(UnifiedWorkout.self, from: data)
            .refreshed(with: [updatedWatch])
        #expect(restored.countedRecordings == [local])
        restored.split()
        #expect(restored.countedRecordings == [local, updatedWatch])
        restored.undo()
        #expect(restored.countedRecordings == [local])
        restored.undo()
        #expect(restored.countedRecordings == [updatedWatch])
    }

    @Test(arguments: [true, false])
    func conflictingEditsRequireExplicitChoice(useLocal: Bool) throws {
        var workout = UnifiedWorkout(id: "push", title: "Push A", recordings: [local, watch])
        workout.merge()
        workout.receiveConflict(local: .init(decision: workout.decision, label: "iPhone · 08:10"),
                                remote: .init(decision: .separate, label: "Pixel · 08:25"))
        let conflict = try #require(workout.conflict)
        workout.merge()
        workout.keepSeparate()
        workout.pickPrimary(local.id)
        workout.undo()
        #expect(workout.decision == .pending)
        #expect(workout.countedRecordings.count == 2)
        #expect(workout.conflict == conflict)
        workout.resolveConflict(useLocal: useLocal)
        #expect(workout.conflict == nil)
        #expect(workout.decision == (useLocal ? conflict.local.decision : conflict.remote.decision))
        #expect(workout.countedRecordings.count == (useLocal ? 1 : 2))
        let data = try JSONEncoder().encode(workout)
        var reloaded = try JSONDecoder().decode(UnifiedWorkout.self, from: data).refreshed(with: [watch])
        reloaded.undo()
        #expect(reloaded.conflict == conflict)
        #expect(reloaded.countedRecordings == [local, watch])
    }
}

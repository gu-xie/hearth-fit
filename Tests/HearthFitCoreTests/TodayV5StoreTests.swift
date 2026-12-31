import Foundation
import Testing
@testable import HearthFitCore

@MainActor
struct TodayV5StoreTests {
    private func makeStore() -> WorkoutStore {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("today-v5-tests-\(UUID().uuidString).json")
        let store = WorkoutStore(file: LocalLog(url: url))
        var setup = TrainingSetup(log: store.log)
        setup.days = 3
        setup.goal = .balanced
        setup.minutes = 45
        setup.gym = Gym(name: "Full gym", equipment: Set(Equipment.allCases), unit: .lb)
        _ = store.finishSetup(setup)
        return store
    }

    @Test("Lighter plan from Health only applies on low readiness for unstarted today plan and undoes cleanly")
    func lighterPlanSwapAndUndo() {
        let store = makeStore()
        let today = store.coachDate
        #expect(store.canUseLighterPlan(readiness: 41, day: today))
        #expect(!store.canUseLighterPlan(readiness: 82, day: today))
        #expect(!store.canUseLighterPlan(readiness: nil, day: today))

        let originalSplit = store.split
        let originalExercises = store.exercises

        let applied = store.useLighterPlan(readiness: 41, day: today)
        #expect(applied)
        #expect(store.split == .light)
        #expect(!store.canUseLighterPlan(readiness: 41, day: today))
        #expect(store.canUndoLighterPlan)

        let undone = store.undoLighterPlan()
        #expect(undone)
        #expect(store.split == originalSplit)
        #expect(store.exercises == originalExercises)
        #expect(store.canUseLighterPlan(readiness: 41, day: today))
    }

    @Test("Lighter plan from Health refuses customized drafts, manual picks, active workouts, and future days")
    func lighterPlanGuards() {
        let customized = makeStore()
        if let first = customized.exercises.first {
            customized.toggleHold(first)
        }
        #expect(!customized.canUseLighterPlan(readiness: 41, day: customized.coachDate))
        #expect(!customized.useLighterPlan(readiness: 41, day: customized.coachDate))

        let manual = makeStore()
        manual.switchTo(.legs)
        #expect(!manual.canUseLighterPlan(readiness: 41, day: manual.coachDate))
        #expect(!manual.useLighterPlan(readiness: 41, day: manual.coachDate))

        let active = makeStore()
        active.start()
        #expect(active.log.active != nil)
        #expect(!active.canUseLighterPlan(readiness: 41, day: active.coachDate))
        #expect(!active.useLighterPlan(readiness: 41, day: active.coachDate))

        let future = makeStore()
        let tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: future.coachDate)!
        #expect(!future.canUseLighterPlan(readiness: 41, day: tomorrow))
        #expect(!future.useLighterPlan(readiness: 41, day: tomorrow))
    }

    @Test("canMixUnpinnedLifts disables when all exercises are pinned and re-enables on release")
    func mixUnpinnedGuard() {
        let store = makeStore()
        #expect(!store.exercises.isEmpty)
        #expect(store.canMixUnpinnedLifts)

        for exercise in store.exercises {
            store.toggleHold(exercise)
        }
        #expect(!store.canMixUnpinnedLifts)

        if let first = store.exercises.first {
            store.toggleHold(first)
        }
        #expect(store.canMixUnpinnedLifts)
    }
}

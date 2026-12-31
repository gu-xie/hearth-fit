import Foundation
import Testing
@testable import HearthFitCore

@MainActor
struct TodaysCallTests {
    private func withDraft(_ run: (WorkoutStore, Date, () -> Void) -> Void) {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        var day = Date(timeIntervalSince1970: 1_768_068_000)
        let store = WorkoutStore(file: LocalLog(url: directory.appendingPathComponent("log.json")), now: { day })
        store.choose(store.log.gyms[2])
        store.chooseMethod(.pushPullLegs)
        run(store, day) { day.addTimeInterval(86400) }
    }

    @Test func onlyTapSwapsAndUndoRestores() {
        withDraft { store, day, _ in
            let original = store.exercises
            let split = store.split
            #expect(store.canUseLighterPlan(readiness: 41, day: day))
            #expect(!store.useLighterPlan(readiness: nil, day: day))
            #expect(!store.useLighterPlan(readiness: 55, day: day))
            #expect(!store.useLighterPlan(readiness: 41, day: day.addingTimeInterval(-86400)))
            #expect(store.exercises == original)
            #expect(store.useLighterPlan(readiness: 41, day: day))
            #expect(store.split == .light)
            #expect(store.undoLighterPlan())
            #expect(store.split == split && store.exercises == original)
            #expect(!store.undoLighterPlan())
        }
    }

    @Test func manualAndConfirmedDraftsRejectStaleTap() {
        withDraft { store, day, _ in
            store.switchTo(.pull)
            #expect(!store.useLighterPlan(readiness: 41, day: day))
            #expect(store.split == .pull)
            store.resumeRotation()
            store.useWeights([store.exercises[0]: 0])
            #expect(store.hasCustomizedDraft)
            #expect(!store.useLighterPlan(readiness: 41, day: day))
            #expect(!store.loads.isEmpty)
        }
    }

    @Test func activeWorkoutCannotBeChanged() {
        withDraft { store, day, _ in
            store.start()
            let active = store.log.active
            #expect(active != nil)
            #expect(!store.useLighterPlan(readiness: 41, day: day))
            #expect(!store.undoLighterPlan())
            #expect(store.log.active == active)
        }
    }

    @Test func expiresNextDayAndUndoProtectsManualChoice() {
        withDraft { store, day, advance in
            #expect(store.useLighterPlan(readiness: 41, day: day))
            advance()
            store.expireLighterPlan()
            #expect(store.split == store.nextDay)
            #expect(store.useLighterPlan(readiness: 41, day: day.addingTimeInterval(86400)))
            store.switchTo(.legs)
            #expect(!store.undoLighterPlan())
            #expect(store.split == .legs)
        }
    }
}

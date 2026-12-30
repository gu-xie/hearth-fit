import Foundation
import Testing
@testable import HearthFitCore

@MainActor @Test func makeFirstMovesAnIntactSupersetAndUndoRestoresTheDraft() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = WorkoutStore(file: LocalLog(url: folder.appending(path: "workout.json")))
    #expect(store.choose(store.log.gyms[0]))
    let bodyweight = UUID(), dumbbells = UUID()
    let pyramid = [SetTarget(load: 20, reps: 12), SetTarget(load: 25, reps: 10), SetTarget(load: 30, reps: 8)]
    let routine = SavedRoutine(name: "Pairs", split: .full, minutes: 45, unit: .lb, lifts: [
        SavedRoutineLift(exercise: .pushUp, pinned: true, sets: [SetTarget(load: 0, reps: 10)], supersetID: bodyweight),
        SavedRoutineLift(exercise: .squat, sets: [SetTarget(load: 0, reps: 12)], supersetID: bodyweight),
        SavedRoutineLift(exercise: .floorPress, sets: pyramid, supersetID: dumbbells),
        SavedRoutineLift(exercise: .dumbbellRow, pinned: true, sets: [SetTarget(load: 20, reps: 8)], supersetID: dumbbells)
    ])
    #expect(store.save { try $0.saveRoutine(routine) })
    let adaptation = try #require(store.adaptRoutine(routine, mode: .exact))
    #expect(store.applyRoutine(adaptation))
    let original = store.exercises
    let loads = store.loads
    let pairs = store.draftSupersets
    let originalTiming = store.timing
    #expect(store.held == [.pushUp, .dumbbellRow])
    #expect(!store.moveDraftExercise(from: 1, to: 0))
    #expect(store.lineupChangeLabel == nil)
    #expect(store.moveDraftExercise(from: 3, to: 0))
    #expect(store.exercises == [.floorPress, .dumbbellRow, .pushUp, .squat])
    #expect(store.held == [.pushUp, .dumbbellRow])
    #expect(store.draftSupersets == pairs && store.loads == loads && store.minutes == 45)
    #expect(store.preview(.floorPress)?.warmups == 1)
    #expect(store.preview(.floorPress)?.sets.filter { !$0.isWarmup } == pyramid)
    #expect(store.setPreference(.less, for: .floorPress, note: "Try a different bench"))
    #expect(store.isReplay && store.activeRoutineName == "Pairs")
    #expect(store.exercises.first == .floorPress && store.log.active == nil)
    store.undoLineupChange()
    #expect(store.exercises == original && store.timing == originalTiming)
    #expect(store.draftSupersets == pairs && store.loads == loads)
    #expect(store.lineupChangeLabel == nil && store.log.preferences[.floorPress] == .less)
    #expect(store.moveDraftExercise(from: 2, to: 0))
    let guide = try #require(store.movementRoutine())
    #expect(guide.items.map(\.id) == store.exercises)
    store.start()
    let active = try #require(store.log.active)
    #expect(active.plan.lifts.map(\.sets) == guide.items.compactMap(\.targets))
    #expect(active.plan.hasValidSupersets && active.plan.isReplay == true)
    #expect(active.next?.exercise == .floorPress && active.next?.target.isWarmup == true)
    #expect(!store.moveDraftExercise(from: 3, to: 0))
    #expect(store.savedRoutines == [routine])
}

@MainActor @Test func editedDraftSurvivesRatingsAndExclusionsCannotReturnThroughUndo() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = WorkoutStore(file: LocalLog(url: folder.appending(path: "workout.json")))
    #expect(store.choose(store.log.gyms[0]))
    let original = store.exercises
    let last = try #require(original.last)
    #expect(store.moveDraftExercise(from: original.count - 1, to: 0))
    #expect(store.hasCustomizedDraft)
    #expect(store.setPreference(.preferred, for: .benchPress))
    #expect(store.exercises == [last] + original.dropLast())
    store.undoLineupChange()
    #expect(store.exercises == original && !store.hasCustomizedDraft)
    #expect(store.moveDraftExercise(from: 1, to: 0))
    #expect(store.setPreference(.excluded, for: .benchPress, keepOrder: true))
    store.undoLineupChange()
    #expect(store.exercises == Array(original.dropFirst()))
    #expect(store.lineupChangeLabel == nil)
}

@MainActor @Test func switchAndReplaceAreLocalAndAnExclusionSurvivesRelaunch() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "workout.json"))
    let store = WorkoutStore(file: file)
    store.choose(store.log.gyms[0])
    store.switchTo(.push)
    #expect(store.exercises.first == .benchPress && store.needsWeights)
    #expect(store.log.defaultSplit == .full)
    let original = store.exercises
    store.replace(.benchPress, with: .squat)
    #expect(store.exercises == original)
    store.toggleHold(.benchPress)
    store.replace(.benchPress, with: .floorPress)
    #expect(store.held == [.floorPress])
    store.undoLineupChange()
    #expect(store.held == [.benchPress])
    #expect(store.exercises == original)
    store.replace(.benchPress, with: .floorPress)
    #expect(store.exercises.first == .floorPress)
    store.setPreference(.excluded, for: .benchPress)
    store.undoLineupChange()
    #expect(!store.exercises.contains(.benchPress))
    store.shuffle()
    #expect(!store.exercises.contains(.benchPress))
    let restored = WorkoutStore(file: file)
    #expect(restored.split == .full)
    #expect(restored.log.preferences[.benchPress] == .excluded)
    restored.switchTo(.push)
    #expect(!restored.exercises.contains(.benchPress))
}

@MainActor @Test func bodyweightSessionDoesNotNeedSetupOrAConnection() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(store.log.gyms[2])
    store.switchTo(.light)
    #expect(!store.needsWeights)
    store.start()
    let first = try #require(store.log.active?.next)
    let success = store.save { try $0.record(first, load: 0, reps: 6) }
    #expect(success)
    let resumed = WorkoutStore(file: file)
    #expect(resumed.log.active?.next?.set == 1)
    resumed.end()
    #expect(resumed.log.history.first?.completed.count == 1)
    #expect(resumed.log.history.first?.plan.split == .light)
    #expect(resumed.split == .full)
    try Data("invalid".utf8).write(to: file.url)
    let failed = WorkoutStore(file: file)
    #expect(failed.loadFailed)
    failed.choose(failed.log.gyms[0])
    #expect(try Data(contentsOf: file.url) == Data("invalid".utf8))
}

@MainActor @Test func optionalPreferenceNotesSurviveRelaunchAndCanBeCleared() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    store.choose(store.log.gyms[2])
    #expect(try file.load().preferenceNotes == nil)
    #expect(store.setPreference(.excluded, for: .pushUp, note: "  Prefer the bench  "))
    let restored = WorkoutStore(file: file)
    #expect(restored.log.preferenceNotes?[.pushUp] == "Prefer the bench")
    #expect(!restored.exercises.contains(.pushUp))
    let tooLong = String(repeating: "a", count: TrainingLog.noteLimit + 1)
    #expect(!restored.setPreference(.neutral, for: .pushUp, note: tooLong))
    #expect(try file.load().preferences[.pushUp] == .excluded)
    #expect(restored.setPreference(.neutral, for: .pushUp))
    #expect(try file.load().preferenceNotes?[.pushUp] == "Prefer the bench")
    #expect(restored.setPreference(.neutral, for: .pushUp, note: " "))
    #expect(try file.load().preferenceNotes == nil)
}

@MainActor @Test func changingGymsResetsDraftWeightsAndKeepsOneSessionSplit() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let file = LocalLog(url: folder.appending(path: "training.json"))
    let store = WorkoutStore(file: file)
    let original = store.log.gyms[0]
    store.choose(original)
    store.setDuration(20)
    store.switchTo(.push)
    store.useWeights([.benchPress: 185])
    #expect(!store.needsWeights)
    let metric = Gym(name: "Hotel", equipment: [.dumbbells], unit: .kg)
    store.choose(metric)
    #expect(store.log.gym == metric && store.log.gyms.count == 4)
    #expect(store.split == .push && store.log.defaultSplit == .full)
    #expect(store.exercises.allSatisfy(metric.supports))
    #expect(store.needsWeights && store.loads.isEmpty)
    #expect(store.preview(.shoulderPress) == nil)
    store.useWeights([.floorPress: 17.5, .shoulderPress: 12.5, .tricepsExtension: 10])
    store.start()
    let active = try #require(store.log.active)
    #expect(active.plan.gym == metric)
    if let warmup = active.next, warmup.target.isWarmup {
        #expect(store.save { try $0.record(warmup, load: warmup.target.load, reps: warmup.target.reps) })
    }
    let position = try #require(store.log.active?.next)
    #expect(store.save { try $0.record(position, load: 17.5, reps: 8) })
    store.end()
    store.choose(original)
    #expect(store.split == .full && store.log.minutes == 20)
    let restored = WorkoutStore(file: file)
    #expect(restored.log.gyms.count == 4)
    #expect(restored.log.history.first?.plan.gym == metric)
    let next = restored.log.suggestion(for: .floorPress, in: metric)
    #expect(next?.load == 15 && next?.change == .missedReps)
    #expect(restored.log.suggestion(for: .floorPress, in: original)?.load == 30)
    #expect(restored.log.history.first?.workingSets.first?.actual.load == 17.5)
}

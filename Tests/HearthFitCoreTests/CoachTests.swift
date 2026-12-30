import Foundation
import Testing
@testable import HearthFitCore

private let coachTime = Date(timeIntervalSince1970: 1_795_000_000)

@MainActor
private func withCoach(_ run: (WorkoutStore, CoachReview) throws -> Void) throws {
    let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: directory) }
    let store = WorkoutStore(file: LocalLog(url: directory.appending(path: "workout.json")), now: { coachTime })
    var setup = TrainingSetup(log: store.log)
    setup.days = 3
    setup.minutes = 30
    setup.startWithSuggestions = true
    #expect(store.finishSetup(setup))
    let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent().appending(path: "HearthFit/Motion/ExerciseGuides.json")
    let guides = try MovementGuide.catalog(from: Data(contentsOf: url))
    try run(store, CoachReview(store: store, guide: { guides[$0] }))
}

private func coachLift(_ exercise: Exercise, _ load: Double = 0, sets: Int = 3, reps: Int = 10) -> PlannedLift {
    PlannedLift(exercise: exercise, sets: Array(repeating: SetTarget(load: load, reps: reps), count: sets))
}

@MainActor @Test func coachReshapeKeepsPinsWarmupsTimeAndUndo() throws {
    try withCoach { store, review in
        let original = store.exercises
        #expect(store.split == .push)
        #expect(original.first == .benchPress)
        store.useWeights([.benchPress: 185])
        store.toggleHold(.benchPress)
        let unchanged = store.log
        let request = CoachPlanRequest(minutes: 20, keep: [.benchPress], focus: .triceps, unavailable: [.lowCable, .highCable])
        #expect(review.propose(.reshape(request)) == .review)
        let choice = try #require(review.proposal)
        guard case .plan(let plan) = choice.item else { Issue.record("Expected Today preview"); return }
        #expect(plan.timing.seconds <= 1_200)
        #expect(plan.lifts.first?.warmups == 4)
        #expect(plan.timing.workSets == 9)
        #expect(plan.exercises.first == .benchPress)
        #expect(plan.exercises.contains { $0.muscle == .triceps })
        #expect(plan.exercises.allSatisfy { $0.gear.isDisjoint(with: request.unavailable) })
        #expect(store.log == unchanged && store.exercises == original)
        #expect(review.confirm(choice.id))
        #expect(store.minutes == 20 && store.log.minutes == 30)
        #expect(store.log == unchanged && store.timing == plan.timing)
        #expect(store.preview(.benchPress)?.sets == plan.lifts[0].sets)
        #expect(plan.timing.rest(after: 4, in: plan.lifts[0]) == 150)
        review.undo()
        #expect(store.minutes == 30 && store.exercises == original && store.held == [.benchPress])
        #expect(store.loads[.benchPress] == 185 && store.log == unchanged)
        #expect(review.propose(.reshape(.init(minutes: 20, unavailable: [.bench]))) == .unavailable)
        #expect(throws: TrainingError.self) { try store.coachPlan(.init(minutes: 10)) }
        let stale = try store.coachPlan(request)
        store.toggleHold(.benchPress)
        #expect(throws: TrainingError.self) { try store.applyCoachPlan(stale) }
    }
}

@MainActor @Test func coachCorrectedVoiceSetNeedsOneCurrentTapAndUsesRealRest() throws {
    try withCoach { store, review in
        let gym = try #require(store.log.gym)
        let plan = WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [coachLift(.benchPress, 155, reps: 5)])
        #expect(store.save { try $0.begin(plan, at: coachTime) })
        let unchanged = store.log
        #expect(review.propose(.draftSet(.benchPress, 155, .lb, 4, 2), callID: "first") == .review)
        let first = try #require(review.proposal?.id)
        #expect(review.propose(.draftSet(nil, nil, nil, 5, nil), callID: "correction") == .review)
        let correct = try #require(review.proposal?.id)
        review.cancel(["first"])
        #expect(!review.confirm(first))
        #expect(unchanged == store.log)
        #expect(review.confirm(correct))
        #expect(!review.confirm(correct))
        let session = try #require(store.log.active)
        #expect(session.completed.count == 1 && session.completed.last?.repsInReserve == 2)
        #expect(session.completed.last?.actual == SetTarget(load: 155, reps: 5))
        #expect(session.restUntil == coachTime.addingTimeInterval(150))
        #expect(review.propose(.guide(nil, phase: "Lower", angle: "Overhead", halfSpeed: true)) == .review)
        guard case .guide(let clip) = review.proposal?.item else { Issue.record("Missing guide"); return }
        #expect(clip.angle == 1 && clip.phase == 0 && clip.start == 0 && clip.end == 2 && clip.halfSpeed)
        #expect(store.log.active == session)
        review.discard()
        review.undo()
        #expect(store.log == unchanged)
        #expect(review.propose(.draftSet(nil, 156, .lb, 5, 1)) == .unavailable)
        #expect(review.propose(.draftSet(nil, 155, .kg, 5, 1)) == .unavailable)
        #expect(review.propose(.draftSet(.curl, 155, .lb, 5, 1)) == .unavailable)
        #expect(review.propose(.draftSet(nil, 155, .lb, 5, 1), callID: "current") == .review)
        let cancelled = try #require(review.proposal?.id)
        review.cancel(["current"])
        #expect(!review.confirm(cancelled) && store.log == unchanged)
    }
}

@MainActor @Test func coachUndoCannotRemoveAManuallyCorrectedSet() throws {
    try withCoach { store, review in
        let gym = try #require(store.log.gym)
        let plan = WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [coachLift(.benchPress, 155)])
        #expect(store.save { try $0.begin(plan, at: coachTime) })
        review.propose(.draftSet(nil, 155, nil, 5, nil))
        let proposal = try #require(review.proposal)
        #expect(review.confirm(proposal.id))
        #expect(review.canUndo)
        let session = try #require(store.log.active)
        let set = try #require(session.completed.last)
        #expect(store.save {
            try $0.correctLastSet(workout: session.id, expected: set, load: 155, reps: 5, effort: 2)
        })
        let corrected = store.log
        #expect(!review.canUndo)
        review.undo()
        #expect(store.log == corrected)
        #expect(!review.canUndo)
    }
}

@MainActor @Test func coachStaleReviewCannotOverwriteManualOrLockScreenChanges() throws {
    try withCoach { store, review in
        let gym = try #require(store.log.gym)
        let plan = WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [coachLift(.benchPress, 155)])
        #expect(store.save { try $0.begin(plan, at: coachTime) })
        review.propose(.draftSet(nil, 155, nil, 5, nil))
        let pending = try #require(review.proposal)
        let first = try #require(store.log.active?.next)
        #expect(store.save { try $0.record(first, load: 155, reps: 4, at: coachTime) })
        #expect(!review.confirm(pending.id))
        #expect(store.log.active?.completed.count == 1)
        review.propose(.rest(0))
        let skip = try #require(review.proposal)
        #expect(store.adjustRest(by: 15))
        #expect(!review.confirm(skip.id))
        #expect(store.log.active?.restUntil == coachTime.addingTimeInterval(165))
        review.propose(.rest(-15))
        let adjust = try #require(review.proposal)
        #expect(review.confirm(adjust.id))
        #expect(store.log.active?.restUntil == coachTime.addingTimeInterval(150))
        review.propose(.rest(0))
        let stop = try #require(review.proposal)
        #expect(review.confirm(stop.id))
        #expect(store.log.active?.restUntil == nil)
    }
}

@MainActor @Test func coachBusyBenchMovesOnlyEligibleLiftsAndLocksAfterA1() throws {
    try withCoach { store, review in
        let gym = try #require(store.log.gym)
        let plan = WorkoutPlan(gym: gym, split: .full, minutes: 30, lifts: [
            coachLift(.cablePushdown, 20, sets: 1), coachLift(.benchPress, 155),
            coachLift(.calfRaise), coachLift(.facePull, 20)
        ])
        #expect(store.save { try $0.begin(plan, at: coachTime) })
        let first = try #require(store.log.active?.next)
        #expect(store.save { try $0.record(first, load: 20, reps: 10, at: coachTime) })
        let starting = store.log
        review.propose(.pair(.cable))
        let choice = try #require(review.proposal)
        #expect(review.confirm(choice.id))
        let active = try #require(store.log.active)
        #expect(active.plan.lifts.map(\.exercise) == [.cablePushdown, .facePull, .calfRaise, .benchPress])
        #expect(active.plan.supersetPartner(of: 1) == 2)
        #expect(active.completed == starting.active?.completed && active.restUntil == starting.active?.restUntil)
        review.undo()
        #expect(store.log == starting)
        review.propose(.pair(.cable))
        let again = try #require(review.proposal)
        #expect(review.confirm(again.id))
        let position = try #require(store.log.active?.next)
        #expect(store.save { try $0.record(position, load: 20, reps: 10, at: coachTime) })
        let completed = store.log
        review.undo()
        #expect(store.log == completed && store.log.active?.next?.exercise == .calfRaise)
        #expect(review.propose(.pair(.cable)) == .unavailable)
    }
}

@Test func coachExplanationIdentifiesOnlyActualTenPercentBlocks() throws {
    var log = TrainingLog()
    let home = Gym(name: "Home", equipment: [.dumbbells])
    try log.saveGym(home)
    log.setLoadingScheme(.doubleProgression, for: .shoulderPress)
    let plan = WorkoutPlan(gym: home, split: .push, minutes: 30, lifts: [coachLift(.shoulderPress, 30, reps: 12)])
    for day in [2, 1] {
        let date = coachTime.addingTimeInterval(Double(day) * -86_400)
        try log.begin(plan, at: date)
        while let position = log.active?.next { try log.record(position, load: 30, reps: 12, effort: 2, at: date) }
        try log.end(at: date)
        if day == 2 { #expect(log.suggestion(for: .shoulderPress, in: home, at: coachTime)?.cappedStep == nil) }
    }
    let held = log.suggestion(for: .shoulderPress, in: home, at: coachTime)
    #expect(held?.load == 30 && held?.cappedStep == 35)
    var alt = Gym(name: "Dumbbells", equipment: [.dumbbells])
    alt.dumbbell = try #require(.exact([25, 30, 32.5, 35]))
    let progression = log.suggestion(for: .shoulderPress, in: alt, at: coachTime)
    #expect(progression?.load == 32.5 && progression?.change == .progress && progression?.cappedStep == nil)
    #expect(log.gym == home)
}

@MainActor @Test func coachOneOffPriorityFollowsSplitAndIsConsumedOnlyByWork() throws {
    try withCoach { store, review in
        let gym = try #require(store.log.gym)
        let prior = store.log
        review.propose(.prioritize(.lateralRaise, .push))
        let choice = try #require(review.proposal)
        #expect(review.confirm(choice.id))
        #expect(store.log.coachPriority?.exercise == .lateralRaise)
        #expect(store.exercises[0] == .benchPress && store.exercises[1] == .lateralRaise)
        review.undo()
        #expect(store.log == prior)
        #expect(store.savePriority(.init(split: .push, exercise: .lateralRaise)))
        for mode in 0...3 {
            let exercise: Exercise = mode == 0 ? .curl : .lateralRaise
            let plan = WorkoutPlan(gym: gym, split: mode == 0 ? .pull : .push, minutes: 30,
                                   lifts: [coachLift(exercise, 10)], isReplay: mode == 1 ? true : nil)
            #expect(store.save { try $0.begin(plan, at: coachTime) })
            if mode != 2 {
                let position = try #require(store.log.active?.next)
                #expect(store.save { try $0.record(position, load: 10, reps: 10, at: coachTime) })
            }
            store.end()
            #expect((store.log.coachPriority != nil) == (mode != 3))
        }
        #expect(store.log.savedRoutines == prior.savedRoutines)
        let recent = CoachPriority(split: .push, exercise: .lateralRaise).completion(in: store.log)
        #expect(recent.planned == 2 && recent.finished == 2)
    }
}

@MainActor @Test func coachRackNeedsConfirmedPairsAndRestoresOriginalGymAcrossRelaunch() throws {
    let lines = ["10 lb", "15", "20", "20 KG", "25?", "2,5kg", "seat 4", "∞", "1e2", "0x20", "1e999"]
    #expect(TravelRack.candidates(from: lines) == [2.5, 10, 15, 20])
    #expect(throws: TrainingError.self) { try TravelRack(unit: .lb, weights: []) }
    #expect(throws: TrainingError.self) { try TravelRack(unit: .lb, weights: [.infinity]) }
    try withCoach { store, review in
        let original = store.log
        let rack = try TravelRack(unit: .lb, weights: [20, 10, 15, 10])
        #expect(rack.weights == [10, 15, 20])
        var draft = try store.travelDraft(rack)
        #expect(store.log == original)
        #expect(draft.exercises.allSatisfy { $0.gear.isSubset(of: [.dumbbells]) })
        for lift in draft.exercises where lift.gear.contains(.dumbbells) { draft.weights[lift] = 15 }
        let first = try #require(draft.exercises.first { $0.gear.contains(.dumbbells) })
        var invalid = draft
        invalid.weights[first] = 25
        #expect(throws: TrainingError.self) { try invalid.plan(using: original) }
        for finish in [false, true] {
            review.propose(.rack(rack.weights, .lb))
            let choice = try #require(review.proposal)
            #expect(!review.confirm(choice.id))
            #expect(review.confirm(choice.id, travel: draft))
            store.reload()
            #expect(store.log.active?.plan.gym.dumbbell.available == rack.weights)
            #expect(store.log.temporaryGymReturnID == original.selectedGymID)
            #expect(store.log.isValid && store.log.isolating(history: []).isValid)
            if finish {
                let position = try #require(store.log.active?.next)
                #expect(store.save { try $0.record(position, load: position.target.load, reps: 5, at: coachTime) })
            }
            store.end()
            #expect(store.log.gym == original.gym && store.log.gyms == original.gyms)
            #expect(store.log.temporaryGymReturnID == nil)
        }
        #expect(store.log.history.first?.plan.gym.equipment == [.dumbbells])
    }
}

@MainActor @Test func coachMachineNotesStayAtOneStationAndSurviveValidatedExport() throws {
    try withCoach { store, review in
        let gym = try #require(store.log.gym)
        let old = store.log
        #expect(review.propose(.setup(.benchPress, "Window", 4, .middle)) == .unavailable)
        review.propose(.setup(.machineChestPress, "Window", 4, .middle))
        let proposal = try #require(review.proposal)
        #expect(store.log == old)
        #expect(review.confirm(proposal.id))
        #expect(store.log.notes(for: .machineChestPress).first?.seat == 4)
        review.propose(.setup(.machineChestPress, " window ", 6, .outer))
        let replacement = try #require(review.proposal)
        #expect(review.confirm(replacement.id))
        #expect(store.log.notes(for: .machineChestPress).count == 1)
        review.undo()
        #expect(store.log.notes(for: .machineChestPress).first?.seat == 4)
        review.propose(.setup(.machineChestPress, "Door", 3, .wide))
        let door = try #require(review.proposal)
        #expect(review.confirm(door.id))
        #expect(store.log.notes(for: .machineChestPress).count == 2)
        let data = try Data(contentsOf: store.logURL)
        let log = try LocalLog.decode(data)
        #expect(!String(decoding: data, as: UTF8.self).lowercased().contains("transcript"))
        #expect(log == store.log && log.gym == gym)
        var malformed = log
        malformed.stationNotes?[0].seat = 0
        #expect(throws: TrainingError.self) { try LocalLog.decode(JSONEncoder().encode(malformed)) }
        malformed = log
        malformed.temporaryGymReturnID = gym.id
        #expect(!malformed.isValid)
        #expect(store.choose(Gym(name: "Other", equipment: gym.equipment)))
        #expect(store.log.notes(for: .machineChestPress).isEmpty)
        #expect(store.choose(gym))
        #expect(store.log.notes(for: .machineChestPress).count == 2)
    }
}

@MainActor @Test func coachVoiceUsesTheVisibleEditedTargetOnlyForTheMatchingSet() throws {
    try withCoach { store, _ in
        let gym = try #require(store.log.gym)
        let plan = WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [coachLift(.benchPress, 155)])
        #expect(store.save { try $0.begin(plan, at: coachTime) })
        let position = try #require(store.log.active?.next)
        let edited = SetTarget(load: 150, reps: 8)
        let review = CoachReview(store: store, edited: (position, edited), guide: { _ in nil })
        #expect(review.displayedTarget(for: position) == edited)
        review.propose(.draftSet(nil, nil, nil, 6, 1))
        guard case .set(let value) = review.proposal?.item else { Issue.record("Missing set draft"); return }
        #expect(value.load == 150 && value.reps == 6 && value.effort == 1)
        review.propose(.draftSet(nil, 160, nil, 7, 2))
        let choice = try #require(review.proposal)
        #expect(review.confirm(choice.id))
        let next = try #require(store.log.active?.next)
        #expect(review.displayedTarget(for: next) == next.target)
        #expect(store.log.active?.completed.last?.actual == SetTarget(load: 160, reps: 7))
    }
}

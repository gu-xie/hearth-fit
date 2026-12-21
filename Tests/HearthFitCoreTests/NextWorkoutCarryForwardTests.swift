import Foundation
import Testing
@testable import HearthFitCore

private func makeLbGym() -> Gym {
    var gym = Gym(name: "Full LB", equipment: [.barbell, .dumbbells, .bench, .rack, .pullUpBar], unit: .lb)
    gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
    gym.setInventory(LoadRange(minimum: 5, increment: 5, maximum: 100), for: .dumbbells)
    return gym
}

private func makeKgGym() -> Gym {
    var gym = Gym(name: "Full KG", equipment: [.dumbbells, .bench], unit: .kg)
    gym.setInventory(LoadRange(minimum: 2.5, increment: 2.5, maximum: 50), for: .dumbbells)
    return gym
}

private func recordSession(
    log: inout TrainingLog,
    gym: Gym,
    exercise: Exercise,
    prescribed: [SetTarget],
    actuals: [(load: Double, reps: Int, effort: Int?)],
    split: Split = .pull,
    at date: Date
) throws {
    let lift = PlannedLift(exercise: exercise, sets: prescribed)
    let plan = WorkoutPlan(gym: gym, split: split, minutes: 30, lifts: [lift], isReplay: true)
    try log.begin(plan, at: date)
    for actual in actuals {
        let pos = try #require(log.active?.next)
        try log.record(pos, load: actual.load, reps: actual.reps, effort: actual.effort, at: date)
    }
    try log.end(at: date)
}

@Test func raisingWeightAndKeepingRepsCarriesIntoNextWorkout() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.strength)

    let prescribed = Array(repeating: SetTarget(load: 15, reps: 8, isWarmup: false), count: 3)
    let actuals = Array(repeating: (load: 50.0, reps: 8, effort: Optional(2)), count: 3)
    try recordSession(log: &log, gym: gym, exercise: .curl, prescribed: prescribed, actuals: actuals, at: base)

    let suggestion = try #require(log.suggestion(for: .curl, in: gym, at: base.addingTimeInterval(86_400)))
    #expect(suggestion.load == 50)
    #expect(suggestion.change == .repeatLoad)

    let sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(sets.map(\.load) == [50, 50, 50])
    #expect(sets.map(\.reps) == [8, 8, 8])
}

@Test func raisingWeightWithLowerRepsIsLoadOverrideNotMissedReps() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.balanced)

    let prescribed = Array(repeating: SetTarget(load: 15, reps: 10, isWarmup: false), count: 3)
    let actuals = Array(repeating: (load: 50.0, reps: 8, effort: Optional(2)), count: 3)
    try recordSession(log: &log, gym: gym, exercise: .curl, prescribed: prescribed, actuals: actuals, at: base)

    let suggestion = try #require(log.suggestion(for: .curl, in: gym, at: base.addingTimeInterval(86_400)))
    #expect(suggestion.load == 50)
    #expect(suggestion.change == .repeatLoad)

    let sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(sets.map(\.load) == [50, 50, 50])
    #expect(sets.map(\.reps) == [8, 8, 8])
}

@Test func raisingWeightWithLowerRepsAndRIRZeroTriggersHighEffortAndKeepsReps() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.balanced)

    let prescribed = Array(repeating: SetTarget(load: 15, reps: 10, isWarmup: false), count: 3)
    let actuals = Array(repeating: (load: 50.0, reps: 8, effort: Optional(0)), count: 3)
    try recordSession(log: &log, gym: gym, exercise: .curl, prescribed: prescribed, actuals: actuals, at: base)

    let suggestion = try #require(log.suggestion(for: .curl, in: gym, at: base.addingTimeInterval(86_400)))
    #expect(suggestion.change == .highEffort)
    #expect(suggestion.load == 45)

    let carried = LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: log.history)
    #expect(carried == 8)

    let sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: try #require(suggestion.load), in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(sets.map(\.reps) == [8, 8, 8])
}

@Test func customRepIncreasePersistsAcrossVerbatimNextWorkoutAndDeloadPreservesTarget() throws {
    let t1 = Date(timeIntervalSince1970: 1_765_000_000)
    let t2 = t1.addingTimeInterval(2 * 86_400)
    let t3 = t2.addingTimeInterval(2 * 86_400)
    let t4 = t3.addingTimeInterval(2 * 86_400)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.balanced)

    // Workout 1: 15×10 prescribed -> user logs 50×12
    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 15, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 50.0, reps: 12, effort: Optional(2)), count: 3),
        at: t1
    )

    let s2 = try #require(log.suggestion(for: .curl, in: gym, at: t2))
    #expect(s2.load == 50)
    #expect(s2.change == .repeatLoad)
    let w2Sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(w2Sets.map(\.reps) == [12, 12, 12])

    // Workout 2: user logs 50×12 verbatim
    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: w2Sets,
        actuals: Array(repeating: (load: 50.0, reps: 12, effort: Optional(2)), count: 3),
        at: t2
    )

    let s3 = try #require(log.suggestion(for: .curl, in: gym, at: t3))
    #expect(s3.load == 50)
    #expect(s3.change == .repeatLoad)
    let w3Sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(w3Sets.map(\.reps) == [12, 12, 12])

    // Workout 3: missed reps at same load (50×12 prescribed -> 50×9 logged)
    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: w3Sets,
        actuals: Array(repeating: (load: 50.0, reps: 9, effort: Optional(1)), count: 3),
        at: t3
    )

    let s4 = try #require(log.suggestion(for: .curl, in: gym, at: t4))
    #expect(s4.change == .missedReps)
    #expect(s4.load == 45)
    let w4Sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 45, in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(w4Sets.map(\.reps) == [12, 12, 12])
}

@Test func standardMissedRepsWithoutPriorOverrideDeloadsAndKeepsGoalReps() throws {
    let t1 = Date(timeIntervalSince1970: 1_765_000_000)
    let t2 = t1.addingTimeInterval(2 * 86_400)
    let gym = makeKgGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.balanced)

    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 17.5, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 17.5, reps: 8, effort: Optional(1)), count: 3),
        at: t1
    )

    let s = try #require(log.suggestion(for: .curl, in: gym, at: t2))
    #expect(s.change == .missedReps)
    #expect(s.load == 15)
    #expect(LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: log.history) == nil)
    let sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 15, in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(sets.map(\.reps) == [10, 10, 10])
}

@Test func verbatimSessionUnderStrengthAdoptsBalancedRepsWhenGoalChanges() throws {
    let t1 = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.strength)

    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 50, reps: 8, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 50.0, reps: 8, effort: Optional(2)), count: 3),
        at: t1
    )

    #expect(LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: log.history) == nil)
    log.setGoal(.balanced)
    let sets = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: gym.range(for: .curl), scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(sets.map(\.reps) == [10, 10, 10])
}

@Test func nonUniformSchemeBreaksPriorStraightRepStreak() throws {
    let t1 = Date(timeIntervalSince1970: 1_765_000_000)
    let t2 = t1.addingTimeInterval(2 * 86_400)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.balanced)

    // Override establishes 12-rep straight streak.
    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 15, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 50.0, reps: 12, effort: Optional(2)), count: 3),
        at: t1
    )
    #expect(LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: log.history) == 12)

    // Ramp pyramid session breaks the streak.
    let ramp = [
        SetTarget(load: 35, reps: 10, isWarmup: false),
        SetTarget(load: 40, reps: 8, isWarmup: false),
        SetTarget(load: 45, reps: 6, isWarmup: false)
    ]
    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: ramp,
        actuals: ramp.map { (load: $0.load, reps: $0.reps, effort: Optional(2)) },
        at: t2
    )
    #expect(LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: log.history) == nil)

    // Also verify topSetBackOff breaks a streak independently.
    var backOffLog = TrainingLog()
    try backOffLog.saveGym(gym)
    backOffLog.setGoal(.balanced)
    try recordSession(
        log: &backOffLog, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 15, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 50.0, reps: 12, effort: Optional(2)), count: 3),
        at: t1
    )
    let backOff = [
        SetTarget(load: 50, reps: 8, isWarmup: false),
        SetTarget(load: 40, reps: 10, isWarmup: false),
        SetTarget(load: 40, reps: 10, isWarmup: false)
    ]
    try recordSession(
        log: &backOffLog, gym: gym, exercise: .curl,
        prescribed: backOff,
        actuals: backOff.map { (load: $0.load, reps: $0.reps, effort: Optional(2)) },
        at: t2
    )
    #expect(LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: backOffLog.history) == nil)
}

@Test func beforeDateFilteringExcludesNewerSessionsFromSuggestionAndCarryForward() throws {
    let t1 = Date(timeIntervalSince1970: 1_765_000_000)
    let t2 = t1.addingTimeInterval(2 * 86_400)
    let between = t1.addingTimeInterval(86_400)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.balanced)

    // Older session: 30×10 -> 30×10
    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 30, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 30.0, reps: 10, effort: Optional(2)), count: 3),
        at: t1
    )
    // Newer session: 30×10 -> 50×8 (would override load and reps if not filtered)
    try recordSession(
        log: &log, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 30, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 50.0, reps: 8, effort: Optional(2)), count: 3),
        at: t2
    )

    #expect(LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: log.history, before: between) == nil)
    #expect(LoadingSchemeBuilder.carriedStraightReps(for: .curl, history: log.history, before: t2) == 8)

    let earlierSuggestion = try #require(log.suggestion(for: .curl, in: gym, at: between))
    #expect(earlierSuggestion.load == 30)
    #expect(earlierSuggestion.change == .repeatLoad)

    let latestSuggestion = try #require(log.suggestion(for: .curl, in: gym, at: t2.addingTimeInterval(60)))
    #expect(latestSuggestion.load == 50)
    #expect(latestSuggestion.change == .repeatLoad)
}

@Test func addedWeightAndPureBodyweightCarryForwardCorrectly() throws {
    let t1 = Date(timeIntervalSince1970: 1_765_000_000)
    let t2 = t1.addingTimeInterval(2 * 86_400)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setGoal(.balanced)

    // Added-weight bodyweight: pullUp 0×10 -> +25 lb × 8
    try recordSession(
        log: &log, gym: gym, exercise: .pullUp,
        prescribed: Array(repeating: SetTarget(load: 0, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 25.0, reps: 8, effort: Optional(2)), count: 3),
        at: t1
    )
    let pullSuggestion = try #require(log.suggestion(for: .pullUp, in: gym, at: t2))
    #expect(pullSuggestion.load == 25)
    #expect(pullSuggestion.change == .repeatLoad)
    let pullSets = LoadingSchemeBuilder.workingSets(
        for: .pullUp, topLoad: 25, in: nil, scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(pullSets.map(\.load) == [25, 25, 25])
    #expect(pullSets.map(\.reps) == [8, 8, 8])

    // Pure bodyweight: pushUp 0×10 -> 0×14
    try recordSession(
        log: &log, gym: gym, exercise: .pushUp,
        prescribed: Array(repeating: SetTarget(load: 0, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 0.0, reps: 14, effort: Optional(2)), count: 3),
        split: .push,
        at: t1
    )
    let pushSets = LoadingSchemeBuilder.workingSets(
        for: .pushUp, topLoad: 0, in: nil, scheme: .straight,
        light: false, history: log.history, unit: gym.unit, goal: log.effectiveGoal
    )
    #expect(pushSets.map(\.load) == [0, 0, 0])
    #expect(pushSets.map(\.reps) == [14, 14, 14])
}

@Test func doubleProgressionHandlesRaisedLoadPartialSetsAndMissedReps() throws {
    let t1 = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    let range = gym.range(for: .curl)

    // Case A: 15×10 -> 50×12 full 3 sets -> targets 50×13
    var logA = TrainingLog()
    try logA.saveGym(gym)
    try recordSession(
        log: &logA, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 15, reps: 10, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 50.0, reps: 12, effort: Optional(2)), count: 3),
        at: t1
    )
    let setsA = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: range, scheme: .doubleProgression,
        light: false, history: logA.history, unit: gym.unit
    )
    #expect(setsA.map(\.reps) == [13, 13, 13])

    // Case A partial: 15×10 -> 50×12 partial 1 set -> targets 50×12
    var logAPartial = TrainingLog()
    try logAPartial.saveGym(gym)
    try recordSession(
        log: &logAPartial, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 15, reps: 10, isWarmup: false), count: 3),
        actuals: [(load: 50.0, reps: 12, effort: Optional(2))],
        at: t1
    )
    let setsAPartial = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: range, scheme: .doubleProgression,
        light: false, history: logAPartial.history, unit: gym.unit
    )
    #expect(setsAPartial.map(\.reps) == [12, 12, 12])

    // Case B: 45×12 -> 50×10 full 3 sets (raised load) -> targets 50×11
    var logB = TrainingLog()
    try logB.saveGym(gym)
    try recordSession(
        log: &logB, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 45, reps: 12, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 50.0, reps: 10, effort: Optional(2)), count: 3),
        at: t1
    )
    let setsB = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: range, scheme: .doubleProgression,
        light: false, history: logB.history, unit: gym.unit
    )
    #expect(setsB.map(\.reps) == [11, 11, 11])

    // Case B partial: 45×12 -> 50×10 partial 1 set -> targets 50×10
    var logBPartial = TrainingLog()
    try logBPartial.saveGym(gym)
    try recordSession(
        log: &logBPartial, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 45, reps: 12, isWarmup: false), count: 3),
        actuals: [(load: 50.0, reps: 10, effort: Optional(2))],
        at: t1
    )
    let setsBPartial = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 50, in: range, scheme: .doubleProgression,
        light: false, history: logBPartial.history, unit: gym.unit
    )
    #expect(setsBPartial.map(\.reps) == [10, 10, 10])

    // Case C: 45×12 -> 45×10 (same load, missed reps) -> keeps 12 target reps
    var logC = TrainingLog()
    try logC.saveGym(gym)
    try recordSession(
        log: &logC, gym: gym, exercise: .curl,
        prescribed: Array(repeating: SetTarget(load: 45, reps: 12, isWarmup: false), count: 3),
        actuals: Array(repeating: (load: 45.0, reps: 10, effort: Optional(1)), count: 3),
        at: t1
    )
    let setsC = LoadingSchemeBuilder.workingSets(
        for: .curl, topLoad: 45, in: range, scheme: .doubleProgression,
        light: false, history: logC.history, unit: gym.unit
    )
    #expect(setsC.map(\.reps) == [12, 12, 12])
}

@Test func movementPlaybackTrackerLoopsTwiceThenAutoPausesAndRespectsManualPause() {
    var tracker = MovementPlaybackTracker()
    #expect(tracker.maxLoops == 2)
    #expect(tracker.completedLoops == 0)
    #expect(!tracker.manuallyPaused)
    #expect(tracker.shouldAutoPlay)

    // Plays twice then pauses cleanly without setting manuallyPaused.
    #expect(tracker.handleClipEnded() == true)
    #expect(tracker.completedLoops == 1)
    #expect(tracker.handleClipEnded() == false)
    #expect(tracker.completedLoops == 0)
    #expect(!tracker.manuallyPaused)
    #expect(tracker.shouldAutoPlay)

    // Manual pause persists across resetForNewExercise().
    tracker.userSetPlaying(false)
    #expect(tracker.manuallyPaused)
    #expect(!tracker.shouldAutoPlay)
    tracker.resetForNewExercise()
    #expect(tracker.manuallyPaused)
    #expect(!tracker.shouldAutoPlay)

    // Resuming resets completedLoops for two fresh plays.
    _ = tracker.handleClipEnded()
    #expect(tracker.completedLoops == 1)
    tracker.userSetPlaying(true)
    #expect(!tracker.manuallyPaused)
    #expect(tracker.shouldAutoPlay)
    #expect(tracker.completedLoops == 0)
    #expect(tracker.handleClipEnded() == true)
    #expect(tracker.handleClipEnded() == false)

    // syncedFromExternal(playing:) handles nil, true, and false.
    tracker.syncedFromExternal(playing: false)
    #expect(tracker.manuallyPaused)
    #expect(!tracker.shouldAutoPlay)

    tracker.syncedFromExternal(playing: nil)
    #expect(tracker.manuallyPaused)
    #expect(!tracker.shouldAutoPlay)

    _ = tracker.handleClipEnded()
    #expect(tracker.completedLoops == 1)
    tracker.syncedFromExternal(playing: true)
    #expect(!tracker.manuallyPaused)
    #expect(tracker.shouldAutoPlay)
    #expect(tracker.completedLoops == 0)
}

@Test func movementPlaybackTrackerRoundTripsAutoPauseAndCompletedLoops() {
    var inline = MovementPlaybackTracker()
    // Loop 1 finished -> mid-loop-2 (completedLoops == 1)
    #expect(inline.handleClipEnded() == true)
    let midLoopState = inline.playbackState(
        exercise: .benchPress,
        seconds: 1.5,
        angle: 1,
        halfSpeed: true,
        playerPlaying: true,
        playerFailed: false
    )
    #expect(midLoopState.completedLoops == 1)
    #expect(midLoopState.autoPaused == false)
    #expect(midLoopState.playing == true)

    // Expanding into RoutinePreview preserves completedLoops == 1 so only 1 more loop plays.
    var preview = MovementPlaybackTracker()
    preview.restore(from: midLoopState)
    #expect(preview.completedLoops == 1)
    #expect(!preview.autoPaused)
    #expect(!preview.manuallyPaused)
    #expect(preview.handleClipEnded() == false)
    #expect(preview.autoPaused == true)
    #expect(!preview.manuallyPaused)

    // Closing back to inline preserves autoPaused without setting manuallyPaused.
    let autoPausedState = preview.playbackState(
        exercise: .benchPress,
        seconds: 0,
        angle: 1,
        halfSpeed: true,
        playerPlaying: false,
        playerFailed: false
    )
    #expect(autoPausedState.autoPaused == true)
    #expect(autoPausedState.playing == false)
    #expect(autoPausedState.completedLoops == 0)

    inline.restore(from: autoPausedState)
    #expect(inline.autoPaused == true)
    #expect(!inline.manuallyPaused)
    #expect(inline.shouldAutoPlay == true)

    // Advancing to the next exercise clears autoPaused and plays 2 fresh loops.
    inline.resetForNewExercise()
    #expect(!inline.autoPaused)
    #expect(!inline.manuallyPaused)
    #expect(inline.handleClipEnded() == true)
    #expect(inline.handleClipEnded() == false)
}

@Test func heavyStraightSetCarryForwardDoesNotTriggerFalseMissedRepsDeload() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    var log = TrainingLog()
    try log.saveGym(gym)
    log.setLoadingScheme(.straight, for: .benchPress)

    let built = try PlannedLift.build(.benchPress, in: gym, topLoad: 135, light: false, scheme: .straight, history: log.history, goal: log.effectiveGoal)
    let working = built.sets.filter { !$0.isWarmup }
    #expect(working.map(\.load) == [135, 135, 135])
    #expect(working.map(\.reps) == [5, 5, 5])

    try recordSession(
        log: &log,
        gym: gym,
        exercise: .benchPress,
        prescribed: built.sets,
        actuals: built.sets.map { $0.isWarmup ? (load: $0.load, reps: $0.reps, effort: nil) : (load: 155, reps: 4, effort: Optional(2)) },
        split: .push,
        at: base
    )

    let nextDate = base.addingTimeInterval(2 * 86_400)
    let suggestion = try #require(log.suggestion(for: .benchPress, in: gym, at: nextDate))
    #expect(suggestion.load == 155)
    #expect(suggestion.change == .repeatLoad)

    let nextPlan = try PlannedLift.build(
        .benchPress, in: gym, topLoad: 155, light: false,
        scheme: .straight, history: log.history, before: nextDate, goal: log.effectiveGoal
    )
    let nextWorking = nextPlan.sets.filter { !$0.isWarmup }
    #expect(nextWorking.map(\.load) == [155, 155, 155])
    #expect(nextWorking.map(\.reps) == [4, 4, 4])
}

// MARK: - In-Session Next-Set Carry-Forward Tests

@Test func inSessionStraightSetsCarryForwardUndoAndCodableRoundTrip() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    let lift = PlannedLift(
        exercise: .curl,
        sets: Array(repeating: SetTarget(load: 15, reps: 8, isWarmup: false), count: 3)
    )
    let plan = WorkoutPlan(gym: gym, split: .pull, minutes: 30, lifts: [lift])
    var session = try TrainingSession(plan: plan, startedAt: base)

    // Log Set 1 at 50×8 -> Set 2 & Set 3 carry 50×8.
    let set1 = try #require(session.next)
    try session.record(set1, load: 50, reps: 8, effort: 2, at: base)
    #expect(session.next?.target == SetTarget(load: 50, reps: 8, isWarmup: false))
    #expect(session.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 50, reps: 8, isWarmup: false))
    #expect(session.plan.lifts[0].sets[1] == SetTarget(load: 15, reps: 8, isWarmup: false))

    // Crash-relaunch Codable round-trip preserves carried-forward targets.
    let decoded = try JSONDecoder().decode(TrainingSession.self, from: JSONEncoder().encode(session))
    #expect(decoded.next?.target == SetTarget(load: 50, reps: 8, isWarmup: false))
    #expect(decoded.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 50, reps: 8, isWarmup: false))

    // Log Set 2 at 50×12 -> Set 3 carries 50×12.
    let set2 = try #require(session.next)
    try session.record(set2, load: 50, reps: 12, effort: 2, at: base.addingTimeInterval(60))
    #expect(session.next?.target == SetTarget(load: 50, reps: 12, isWarmup: false))

    // Undo Set 2 -> reverts back to 50×8; undo Set 1 -> reverts back to original 15×8.
    try session.undo()
    #expect(session.next?.target == SetTarget(load: 50, reps: 8, isWarmup: false))
    try session.undo()
    #expect(session.next?.target == SetTarget(load: 15, reps: 8, isWarmup: false))
    #expect(session.effectiveTarget(lift: 0, set: 1) == SetTarget(load: 15, reps: 8, isWarmup: false))
    #expect(session.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 15, reps: 8, isWarmup: false))
}

@Test func inSessionWarmupsStayIsolatedFromWorkingSets() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    let lift = PlannedLift(
        exercise: .benchPress,
        sets: [
            SetTarget(load: 45, reps: 10, isWarmup: true),
            SetTarget(load: 95, reps: 5, isWarmup: true),
            SetTarget(load: 135, reps: 5, isWarmup: false),
            SetTarget(load: 135, reps: 5, isWarmup: false)
        ]
    )
    var session = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [lift]), startedAt: base)

    // Editing Warm-up 1 & 2 never alters Work Set 1.
    try session.record(try #require(session.next), load: 65, reps: 12, effort: nil, at: base)
    #expect(session.next?.target == SetTarget(load: 95, reps: 5, isWarmup: true))
    #expect(session.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 135, reps: 5, isWarmup: false))

    try session.record(try #require(session.next), load: 115, reps: 8, effort: nil, at: base.addingTimeInterval(30))
    #expect(session.next?.target == SetTarget(load: 135, reps: 5, isWarmup: false))

    // Editing Work Set 1 carries into Work Set 2 without altering warm-up effective targets.
    try session.record(try #require(session.next), load: 155, reps: 6, effort: 2, at: base.addingTimeInterval(90))
    #expect(session.next?.target == SetTarget(load: 155, reps: 6, isWarmup: false))
    #expect(session.effectiveTarget(lift: 0, set: 0) == SetTarget(load: 45, reps: 10, isWarmup: true))
    #expect(session.effectiveTarget(lift: 0, set: 1) == SetTarget(load: 95, reps: 5, isWarmup: true))
}

@Test func inSessionRampShiftsByStepClampsAtCeilingAndClampsRepsToOne() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym() // barbell max 315, step 5
    let lift = PlannedLift(
        exercise: .benchPress,
        sets: [
            SetTarget(load: 175, reps: 5, isWarmup: false),
            SetTarget(load: 180, reps: 4, isWarmup: false),
            SetTarget(load: 185, reps: 3, isWarmup: false)
        ]
    )
    var session = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [lift]), startedAt: base)

    // Raise Set 1 from 175×5 to 195×6 -> Set 2 shifts to 200×5, Set 3 to 205×4.
    try session.record(try #require(session.next), load: 195, reps: 6, effort: 2, at: base)
    #expect(session.next?.target == SetTarget(load: 200, reps: 5, isWarmup: false))
    #expect(session.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 205, reps: 4, isWarmup: false))
    #expect(session.changePerSide(to: 200) == 2.5)

    // Clamp load at gym ceiling (315) and reps at 1.
    var clampSession = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [lift]), startedAt: base)
    try clampSession.record(try #require(clampSession.next), load: 315, reps: 1, effort: 0, at: base)
    #expect(clampSession.next?.target == SetTarget(load: 315, reps: 1, isWarmup: false))
    #expect(clampSession.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 315, reps: 1, isWarmup: false))
    #expect(clampSession.changePerSide(to: 315) == 0)
}

@Test func inSessionTopSetBackOffAndChangePerSideStayAccurate() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    let lift = PlannedLift(
        exercise: .floorPress,
        sets: [
            SetTarget(load: 50, reps: 6, isWarmup: false),
            SetTarget(load: 40, reps: 8, isWarmup: false),
            SetTarget(load: 40, reps: 8, isWarmup: false)
        ]
    )
    var session = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [lift]), startedAt: base)

    // Raising Set 1 from 50×6 to 60×6 shifts back-off Sets 2 & 3 to 50×8.
    try session.record(try #require(session.next), load: 60, reps: 6, effort: 2, at: base)
    #expect(session.next?.target == SetTarget(load: 50, reps: 8, isWarmup: false))
    #expect(session.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 50, reps: 8, isWarmup: false))

    // Lowering Set 2 to 45×10 carries 45×10 to Set 3.
    try session.record(try #require(session.next), load: 45, reps: 10, effort: 2, at: base.addingTimeInterval(60))
    #expect(session.next?.target == SetTarget(load: 45, reps: 10, isWarmup: false))

    // Barbell straight-set changePerSide is 0 for the carried load.
    let bbStraight = PlannedLift(
        exercise: .benchPress,
        sets: Array(repeating: SetTarget(load: 135, reps: 5, isWarmup: false), count: 3)
    )
    var bbSession = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [bbStraight]), startedAt: base)
    try bbSession.record(try #require(bbSession.next), load: 155, reps: 5, effort: 2, at: base)
    let carriedLoad = try #require(bbSession.next?.target.load)
    #expect(carriedLoad == 155)
    #expect(bbSession.changePerSide(to: carriedLoad) == 0)
}

@Test func inSessionAddedWeightBodyweightAndBandsCarryForward() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    var gym = makeLbGym()
    gym.equipment.insert(.resistanceBand)

    // Added-weight pull-up straight sets: 0×10 -> +25×8 carries to Sets 2 & 3.
    let pullUp = PlannedLift(
        exercise: .pullUp,
        sets: Array(repeating: SetTarget(load: 0, reps: 10, isWarmup: false), count: 3)
    )
    var pullSession = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .pull, minutes: 30, lifts: [pullUp]), startedAt: base)
    try pullSession.record(try #require(pullSession.next), load: 25, reps: 8, effort: 2, at: base)
    #expect(pullSession.next?.target == SetTarget(load: 25, reps: 8, isWarmup: false))
    #expect(pullSession.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 25, reps: 8, isWarmup: false))

    // Added-weight back-off shifts by delta snapped to addedWeightStep (2.5 lb).
    let pullBackOff = PlannedLift(
        exercise: .pullUp,
        sets: [
            SetTarget(load: 20, reps: 6, isWarmup: false),
            SetTarget(load: 15, reps: 8, isWarmup: false),
            SetTarget(load: 15, reps: 8, isWarmup: false)
        ]
    )
    var backOffSession = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .pull, minutes: 30, lifts: [pullBackOff]), startedAt: base)
    try backOffSession.record(try #require(backOffSession.next), load: 32.5, reps: 6, effort: 2, at: base)
    #expect(backOffSession.next?.target == SetTarget(load: 27.5, reps: 8, isWarmup: false))
    #expect(backOffSession.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 27.5, reps: 8, isWarmup: false))

    // Pure bodyweight/band: bandCurl 0×10 -> 0×14 carries to Sets 2 & 3.
    let band = PlannedLift(
        exercise: .bandCurl,
        sets: Array(repeating: SetTarget(load: 0, reps: 10, isWarmup: false), count: 3)
    )
    var bandSession = try TrainingSession(plan: WorkoutPlan(gym: gym, split: .pull, minutes: 30, lifts: [band]), startedAt: base)
    try bandSession.record(try #require(bandSession.next), load: 0, reps: 14, effort: 2, at: base)
    #expect(bandSession.next?.target == SetTarget(load: 0, reps: 14, isWarmup: false))
    #expect(bandSession.effectiveTarget(lift: 0, set: 2) == SetTarget(load: 0, reps: 14, isWarmup: false))
}

@Test func inSessionSupersetKeepsPartnersIsolatedAndCarriesPerLiftAcrossRounds() throws {
    let base = Date(timeIntervalSince1970: 1_765_000_000)
    let gym = makeLbGym()
    let pairID = UUID()
    let liftA = PlannedLift(
        exercise: .curl,
        sets: Array(repeating: SetTarget(load: 20, reps: 10, isWarmup: false), count: 2),
        supersetID: pairID
    )
    let liftB = PlannedLift(
        exercise: .tricepsExtension,
        sets: Array(repeating: SetTarget(load: 30, reps: 12, isWarmup: false), count: 2),
        supersetID: pairID
    )
    var session = try TrainingSession(
        plan: WorkoutPlan(gym: gym, split: .full, minutes: 30, lifts: [liftA, liftB]),
        startedAt: base
    )

    // Round 1 Lift A edited to 35×8 -> does NOT leak into Round 1 Lift B.
    let a1 = try #require(session.next)
    #expect(a1.exercise == .curl)
    try session.record(a1, load: 35, reps: 8, effort: 2, at: base)

    let b1 = try #require(session.next)
    #expect(b1.exercise == .tricepsExtension)
    #expect(b1.target == SetTarget(load: 30, reps: 12, isWarmup: false))

    // Log Round 1 Lift B at 40×10 -> Round 2 Lift A carries 35×8, Round 2 Lift B carries 40×10.
    try session.record(b1, load: 40, reps: 10, effort: 2, at: base.addingTimeInterval(30))

    let a2 = try #require(session.next)
    #expect(a2.exercise == .curl)
    #expect(a2.target == SetTarget(load: 35, reps: 8, isWarmup: false))
    try session.record(a2, load: 35, reps: 8, effort: 2, at: base.addingTimeInterval(90))

    let b2 = try #require(session.next)
    #expect(b2.exercise == .tricepsExtension)
    #expect(b2.target == SetTarget(load: 40, reps: 10, isWarmup: false))
}

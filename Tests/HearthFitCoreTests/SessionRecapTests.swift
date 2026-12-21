import Foundation
import Testing
@testable import HearthFitCore

private func makeCalendar() -> Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(secondsFromGMT: 0)!
    calendar.firstWeekday = 2 // Monday
    return calendar
}

private func makeGym(unit: WeightUnit = .lb) -> Gym {
    var gym = Gym(
        name: unit == .lb ? "Home LB" : "Home KG",
        equipment: [.barbell, .rack, .bench, .dumbbells],
        unit: unit
    )
    if unit == .lb {
        gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 315), for: .barbell)
        gym.setInventory(LoadRange(minimum: 5, increment: 5, maximum: 100), for: .dumbbells)
    } else {
        gym.setInventory(LoadRange(minimum: 20, increment: 2.5, maximum: 150), for: .barbell)
        gym.setInventory(LoadRange(minimum: 2.5, increment: 2.5, maximum: 50), for: .dumbbells)
    }
    return gym
}

private func makeSession(
    gym: Gym,
    split: Split = .full,
    lifts: [(Exercise, [(load: Double, reps: Int, warmup: Bool, effort: Int?)])],
    at start: Date,
    finish: Bool = true
) throws -> TrainingSession {
    let planned = lifts.map { entry in
        PlannedLift(
            exercise: entry.0,
            sets: entry.1.map { SetTarget(load: $0.load, reps: $0.reps, isWarmup: $0.warmup) }
        )
    }
    let plan = WorkoutPlan(gym: gym, split: split, minutes: 30, lifts: planned, isReplay: true)
    var session = try TrainingSession(plan: plan, startedAt: start)
    var offset: TimeInterval = 60
    for entry in lifts {
        for set in entry.1 {
            let pos = try #require(session.next)
            try session.record(
                pos,
                load: set.load,
                reps: set.reps,
                effort: set.effort,
                at: start.addingTimeInterval(offset)
            )
            offset += 60
        }
    }
    if finish {
        try session.finish(at: start.addingTimeInterval(offset))
    }
    return session
}

@Test func firstWorkoutBaselineVolumePerHandStrengthScoreAndCoreMuscle() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let start = Date(timeIntervalSince1970: 1_765_195_200) // Monday 2025-12-08T12:00:00Z

    let session = try makeSession(
        gym: gym,
        split: .full,
        lifts: [
            (.benchPress, [(45, 10, true, nil), (135, 5, false, 2), (135, 5, false, 2)]),
            (.dumbbellRow, [(40, 10, false, 2), (40, 10, false, 2)]),
            (.plankUpDown, [(0, 20, false, 2)])
        ],
        at: start
    )

    var log = TrainingLog()
    try log.saveGym(gym)
    let recap = SessionRecap.build(for: session, in: log, at: start.addingTimeInterval(1800), calendar: calendar)

    #expect(recap.unit == .lb)
    #expect(recap.workoutNumber == 1)
    #expect(recap.weeklyStreak == 1)
    #expect(recap.workingSets == 5)
    #expect(recap.totalReps == 50)
    // Bench working: 135*5*2 = 1350. Dumbbell row (perHand): 40*10*2*2 = 1600. Plank: 0.
    #expect(abs(recap.totalVolume - 2950.0) < 1e-6)
    #expect(recap.volumeDeltaPercent == nil)
    #expect(recap.strengthScoreBefore == 0)
    #expect(recap.strengthScoreAfter > 0)
    #expect(recap.strengthScoreDelta == recap.strengthScoreAfter)
    #expect(recap.stimulatedMuscles.contains("Chest"))
    #expect(recap.stimulatedMuscles.contains("Back"))
    #expect(recap.stimulatedMuscles.contains("Core"))
    // Baseline milestones capped to at most 2, heavy barbell prioritized.
    let baselines = recap.milestones.filter { $0.kind == .firstBaseline }
    #expect(baselines.count == 2)
    #expect(baselines.first?.exercise == .benchPress)
    #expect(recap.liftGrowth.isEmpty)
    #expect(recap.adaptationNote.contains("Core"))
}

@Test func secondWorkoutDetectsE1RMPRVolumeDeltaLiftGrowthAndScoreChange() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let t1 = Date(timeIntervalSince1970: 1_765_195_200)
    let t2 = t1.addingTimeInterval(2 * 86_400)

    let s1 = try makeSession(
        gym: gym,
        split: .push,
        lifts: [(.benchPress, [(135, 5, false, 2), (135, 5, false, 2)])],
        at: t1
    )
    let s2 = try makeSession(
        gym: gym,
        split: .push,
        lifts: [(.benchPress, [(145, 5, false, 2), (145, 5, false, 2)])],
        at: t2
    )

    var log = TrainingLog()
    try log.saveGym(gym)
    try log.begin(s1.plan, at: t1)
    for set in s1.completed {
        let pos = try #require(log.active?.next)
        try log.record(pos, load: set.actual.load, reps: set.actual.reps, effort: set.repsInReserve, at: set.loggedAt)
    }
    try log.end(at: try #require(s1.finishedAt))

    let recap = SessionRecap.build(for: s2, in: log, at: try #require(s2.finishedAt), calendar: calendar)

    #expect(recap.workoutNumber == 2)
    #expect(recap.milestones.contains { $0.kind == .e1rmPR && $0.exercise == .benchPress })
    let delta = try #require(recap.volumeDeltaPercent)
    #expect(abs(delta - ((1450.0 - 1350.0) / 1350.0) * 100.0) < 1e-4)
    let growth = try #require(recap.liftGrowth.first { $0.exercise == .benchPress })
    #expect(growth.improved)
    #expect(growth.deltaLabel.hasPrefix("+"))
    #expect(recap.strengthScoreDelta > 0)
    #expect(recap.headlineReward.contains("1 Personal Record"))
}

@Test func loadPRDetectedWhenHeavierWeightHasLowerE1RM() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let t1 = Date(timeIntervalSince1970: 1_765_195_200)
    let t2 = t1.addingTimeInterval(2 * 86_400)

    // 135 x 10 -> e1RM = 180 lb; 155 x 2 -> e1RM = 165.3 lb (heavier load, lower e1RM)
    let s1 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 10, false, 2)])], at: t1)
    let s2 = try makeSession(gym: gym, lifts: [(.benchPress, [(155, 2, false, 2)])], at: t2)

    let log = TrainingLog().isolating(history: [s1])
    let recap = SessionRecap.build(for: s2, in: log, at: try #require(s2.finishedAt), calendar: calendar)

    #expect(!recap.milestones.contains { $0.kind == .e1rmPR })
    #expect(recap.milestones.contains { $0.kind == .loadPR && $0.exercise == .benchPress })
}

@Test func twoComfortableSessionsUnlockNextSessionProgress() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let t1 = Date(timeIntervalSince1970: 1_765_195_200)
    let t2 = t1.addingTimeInterval(3 * 86_400)

    // Bench press heavy compound rampPyramid target is 5, 4, 3; logging +2 reps or RIR >= 3 satisfies roomToAdd.
    let sets: [(load: Double, reps: Int, warmup: Bool, effort: Int?)] = [
        (135, 5, false, 3),
        (135, 4, false, 3),
        (135, 3, false, 3)
    ]
    let s1 = try makeSession(gym: gym, split: .push, lifts: [(.benchPress, sets)], at: t1)
    let s2 = try makeSession(gym: gym, split: .push, lifts: [(.benchPress, sets)], at: t2)

    var log = TrainingLog()
    try log.saveGym(gym)
    let isolated = log.isolating(history: [s2, s1])
    let recap = SessionRecap.build(for: s2, in: isolated, at: try #require(s2.finishedAt), calendar: calendar)

    let unlock = try #require(recap.milestones.first { $0.kind == .unlockedProgress && $0.exercise == .benchPress })
    #expect(unlock.detail.contains("140 lb"))
}

@Test func bodyweightAndCoreRepPRAndTotalRepGrowth() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let t1 = Date(timeIntervalSince1970: 1_765_195_200)
    let t2 = t1.addingTimeInterval(2 * 86_400)

    let s1 = try makeSession(
        gym: gym,
        split: .full,
        lifts: [
            (.pushUp, [(0, 10, false, 2), (0, 10, false, 2)]),
            (.birdDog, [(0, 18, false, 2)])
        ],
        at: t1
    )
    let s2 = try makeSession(
        gym: gym,
        split: .full,
        lifts: [
            (.pushUp, [(0, 13, false, 2), (0, 12, false, 2)]),
            (.birdDog, [(0, 22, false, 2)])
        ],
        at: t2
    )

    let log = TrainingLog().isolating(history: [s1])
    let recap = SessionRecap.build(for: s2, in: log, at: try #require(s2.finishedAt), calendar: calendar)

    #expect(recap.totalVolume == 0)
    #expect(recap.volumeDeltaPercent == nil)
    #expect(recap.milestones.contains { $0.kind == .repPR && $0.exercise == .pushUp && $0.detail.contains("+3") })
    #expect(recap.milestones.contains { $0.kind == .repPR && $0.exercise == .birdDog && $0.detail.contains("+4") })
    let pushGrowth = try #require(recap.liftGrowth.first { $0.exercise == .pushUp })
    #expect(pushGrowth.headline == "20 → 25 reps")
    #expect(pushGrowth.deltaLabel == "+5 reps")
    #expect(pushGrowth.improved)
}

@Test func weeklyGoalHitAndMultiWeekStreak() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    // Weeks ending on Monday 2025-12-08, 2025-12-15, 2025-12-22
    let week1 = Date(timeIntervalSince1970: 1_765_195_200)
    let week2 = try #require(calendar.date(byAdding: .weekOfYear, value: 1, to: week1))
    let week3 = try #require(calendar.date(byAdding: .weekOfYear, value: 2, to: week1))
    let week3Earlier = week3.addingTimeInterval(86_400)

    let s1 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: week1)
    let s2 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: week2)
    let s3a = try makeSession(
        gym: gym,
        lifts: [(.benchPress, [(135, 5, false, 2), (135, 5, false, 2), (135, 5, false, 2)])],
        at: week3
    )
    let s3b = try makeSession(
        gym: gym,
        lifts: [(.benchPress, [(135, 5, false, 2), (135, 5, false, 2)])],
        at: week3Earlier
    )

    var log = TrainingLog()
    log.weeklyGoal[.push] = 5
    let recap = SessionRecap.build(
        for: s3b,
        in: log.isolating(history: [s3b, s3a, s2, s1]),
        at: try #require(s3b.finishedAt),
        calendar: calendar
    )

    #expect(recap.workoutNumber == 4)
    #expect(recap.weeklyStreak == 3)
    #expect(recap.milestones.contains { $0.kind == .streak && $0.title.contains("3-week") })
    let pushGoal = try #require(recap.groupProgress.first { $0.group == .push })
    #expect(pushGoal.beforeSets == 3)
    #expect(pushGoal.afterSets == 5)
    #expect(pushGoal.goalSets == 5)
    #expect(pushGoal.hitThisSession)
    #expect(pushGoal.metGoal)
    #expect(recap.milestones.contains { $0.kind == .weeklyGoalHit && $0.group == .push })
    #expect(recap.adaptationNote.contains("weekly set target"))
}

@Test func chronologicalIsolationPreventsFutureSessionContamination() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let t1 = Date(timeIntervalSince1970: 1_765_195_200)
    let t2 = t1.addingTimeInterval(3 * 86_400)

    let s1 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: t1)
    let s2 = try makeSession(gym: gym, lifts: [(.benchPress, [(185, 5, false, 2)])], at: t2)

    let recapWithoutFuture = SessionRecap.build(
        for: s1,
        in: TrainingLog().isolating(history: [s1]),
        at: try #require(s1.finishedAt),
        calendar: calendar
    )
    let recapWithFuture = SessionRecap.build(
        for: s1,
        in: TrainingLog().isolating(history: [s2, s1]),
        at: try #require(s2.finishedAt),
        calendar: calendar
    )

    #expect(recapWithFuture == recapWithoutFuture)
    #expect(recapWithFuture.workoutNumber == 1)
    #expect(recapWithFuture.weeklyStreak == 1)
    #expect(recapWithFuture.milestones.contains { $0.kind == .firstBaseline })
    #expect(!recapWithFuture.milestones.contains { $0.kind == .e1rmPR })
}

@Test func unitInvarianceBetweenLbAndKg() throws {
    let calendar = makeCalendar()
    let t1 = Date(timeIntervalSince1970: 1_765_195_200)
    let t2 = t1.addingTimeInterval(2 * 86_400)

    // Choose exact convertible loads within valid gym increments by using exact LoadRange.
    var exactLB = Gym(name: "Exact LB", equipment: [.barbell, .rack, .bench], unit: .lb)
    let w1lb = 135.0
    let w2lb = 145.0
    exactLB.setInventory(try #require(LoadRange.exact([w1lb, w2lb])), for: .barbell)

    var exactKG = Gym(name: "Exact KG", equipment: [.barbell, .rack, .bench], unit: .kg)
    let w1kg = (WeightUnit.lb.convert(w1lb, to: .kg) * 100).rounded() / 100
    let w2kg = (WeightUnit.lb.convert(w2lb, to: .kg) * 100).rounded() / 100
    exactKG.setInventory(try #require(LoadRange.exact([w1kg, w2kg])), for: .barbell)

    let s1LB = try makeSession(gym: exactLB, split: .push, lifts: [(.benchPress, [(w1lb, 5, false, 2)])], at: t1)
    let s2LB = try makeSession(gym: exactLB, split: .push, lifts: [(.benchPress, [(w2lb, 5, false, 2)])], at: t2)
    let s1KG = try makeSession(gym: exactKG, split: .push, lifts: [(.benchPress, [(w1kg, 5, false, 2)])], at: t1)
    let s2KG = try makeSession(gym: exactKG, split: .push, lifts: [(.benchPress, [(w2kg, 5, false, 2)])], at: t2)

    let recapLB = SessionRecap.build(
        for: s2LB,
        in: TrainingLog().isolating(history: [s2LB, s1LB]),
        at: try #require(s2LB.finishedAt),
        calendar: calendar
    )
    let recapKG = SessionRecap.build(
        for: s2KG,
        in: TrainingLog().isolating(history: [s2KG, s1KG]),
        at: try #require(s2KG.finishedAt),
        calendar: calendar
    )

    #expect(recapLB.milestones.map(\.kind) == recapKG.milestones.map(\.kind))
    #expect(recapLB.strengthScoreBefore == recapKG.strengthScoreBefore)
    #expect(recapLB.strengthScoreAfter == recapKG.strengthScoreAfter)
    #expect(recapLB.strengthScoreDelta == recapKG.strengthScoreDelta)
    let volLB = try #require(recapLB.volumeDeltaPercent)
    let volKG = try #require(recapKG.volumeDeltaPercent)
    #expect(abs(volLB - volKG) < 0.05)
}

@Test func unfinishedCompletedSessionProducesRecapAndLightDayNote() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let start = Date(timeIntervalSince1970: 1_765_195_200)

    let activeCompleted = try makeSession(
        gym: gym,
        split: .light,
        lifts: [(.pushUp, [(0, 6, false, 3), (0, 6, false, 3)])],
        at: start,
        finish: false
    )
    #expect(activeCompleted.finishedAt == nil)

    let recap = SessionRecap.build(
        for: activeCompleted,
        in: TrainingLog(),
        at: start.addingTimeInterval(600),
        calendar: calendar
    )
    #expect(recap.workoutNumber == 1)
    #expect(recap.weeklyStreak == 1)
    #expect(recap.workingSets == 2)
    #expect(recap.totalReps == 12)
    #expect(recap.adaptationNote.contains("Lighter session logged"))
}

@Test func subStepAddedWeightIsRejectedAndExtremeVolumeFormatsSafely() throws {
    let gym = makeGym(unit: .lb)
    #expect(gym.allowsAddedWeight(0))
    #expect(gym.allowsAddedWeight(2.5))
    #expect(!gym.allowsAddedWeight(1e-20))
    #expect(!gym.allowsAddedWeight(0.5))

    let subStepRoutine = SavedRoutine(
        name: "Bad Sub-Step",
        split: .pull,
        minutes: 20,
        unit: .lb,
        sourceGymName: gym.name,
        lifts: [SavedRoutineLift(exercise: .pullUp, sets: [SetTarget(load: 1e-20, reps: 8)])]
    )
    #expect(!subStepRoutine.isValid)

    // Extreme volume and e1RM ratios (0.25 lb vs 2000 lb × 50) format without trapping.
    let calendar = makeCalendar()
    var exactGym = Gym(name: "Extreme", equipment: [.barbell, .rack, .bench], unit: .lb)
    exactGym.setInventory(try #require(LoadRange.exact([0.25, 2000])), for: .barbell)
    let t1 = Date(timeIntervalSince1970: 1_765_195_200)
    let t2 = t1.addingTimeInterval(86_400)

    let tiny = try makeSession(gym: exactGym, split: .push, lifts: [(.benchPress, [(0.25, 1, false, 2)])], at: t1)
    let huge = try makeSession(gym: exactGym, split: .push, lifts: [(.benchPress, [(2000, 50, false, 2)])], at: t2)
    let recap = SessionRecap.build(
        for: huge,
        in: TrainingLog().isolating(history: [huge, tiny]),
        at: try #require(huge.finishedAt),
        calendar: calendar
    )
    #expect(recap.volumeDeltaPercent != nil)
    let growth = try #require(recap.liftGrowth.first { $0.exercise == .benchPress })
    #expect(growth.deltaLabel.contains(">9999%"))
}

@Test func equalStartedAtPreservesRecordedHistoryOrderInsteadOfUUID() throws {
    let calendar = makeCalendar()
    let gym = makeGym(unit: .lb)
    let instant = Date(timeIntervalSince1970: 1_765_195_200)

    let older = try makeSession(gym: gym, split: .push, lifts: [(.benchPress, [(135, 5, false, 2)])], at: instant)
    let newer = try makeSession(gym: gym, split: .push, lifts: [(.benchPress, [(155, 5, false, 2)])], at: instant)

    // Newest-first log.history: index 0 is `newer`, index 1 is `older`.
    let log = TrainingLog().isolating(history: [newer, older])
    let olderRecap = SessionRecap.build(for: older, in: log, at: instant.addingTimeInterval(600), calendar: calendar)
    let newerRecap = SessionRecap.build(for: newer, in: log, at: instant.addingTimeInterval(600), calendar: calendar)

    #expect(olderRecap.workoutNumber == 1)
    #expect(newerRecap.workoutNumber == 2)
    #expect(newerRecap.milestones.contains { $0.kind == .e1rmPR && $0.exercise == .benchPress })
    #expect(!olderRecap.milestones.contains { $0.kind == .e1rmPR })
}

@Test func weeklyStreakHandlesYearBoundaryAndDSTTransitions() throws {
    let gym = makeGym(unit: .lb)

    // Year boundary: Dec 28, 2025 (Sunday) -> Jan 4, 2026 (Sunday) in Monday-start Gregorian calendar.
    let utc = makeCalendar()
    let dec28 = try #require(utc.date(from: DateComponents(year: 2025, month: 12, day: 28, hour: 12)))
    let jan04 = try #require(utc.date(from: DateComponents(year: 2026, month: 1, day: 4, hour: 12)))
    let sDec = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: dec28)
    let sJan = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: jan04)
    let yearRecap = SessionRecap.build(
        for: sJan,
        in: TrainingLog().isolating(history: [sJan, sDec]),
        at: try #require(sJan.finishedAt),
        calendar: utc
    )
    #expect(yearRecap.weeklyStreak == 2)

    // DST spring-forward (2026-03-08) and fall-back (2026-11-01) in America/Chicago.
    var chicago = Calendar(identifier: .gregorian)
    chicago.timeZone = try #require(TimeZone(identifier: "America/Chicago"))
    chicago.firstWeekday = 2

    let springBefore = try #require(chicago.date(from: DateComponents(year: 2026, month: 3, day: 3, hour: 9)))
    let springWeek = try #require(chicago.date(from: DateComponents(year: 2026, month: 3, day: 10, hour: 9)))
    let springAfter = try #require(chicago.date(from: DateComponents(year: 2026, month: 3, day: 17, hour: 9)))
    let sp1 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: springBefore)
    let sp2 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: springWeek)
    let sp3 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: springAfter)
    let springRecap = SessionRecap.build(
        for: sp3,
        in: TrainingLog().isolating(history: [sp3, sp2, sp1]),
        at: try #require(sp3.finishedAt),
        calendar: chicago
    )
    #expect(springRecap.weeklyStreak == 3)

    let fallBefore = try #require(chicago.date(from: DateComponents(year: 2026, month: 10, day: 27, hour: 9)))
    let fallWeek = try #require(chicago.date(from: DateComponents(year: 2026, month: 11, day: 3, hour: 9)))
    let fallAfter = try #require(chicago.date(from: DateComponents(year: 2026, month: 11, day: 10, hour: 9)))
    let fb1 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: fallBefore)
    let fb2 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: fallWeek)
    let fb3 = try makeSession(gym: gym, lifts: [(.benchPress, [(135, 5, false, 2)])], at: fallAfter)
    let fallRecap = SessionRecap.build(
        for: fb3,
        in: TrainingLog().isolating(history: [fb3, fb2, fb1]),
        at: try #require(fb3.finishedAt),
        calendar: chicago
    )
    #expect(fallRecap.weeklyStreak == 3)
}

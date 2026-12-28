import Foundation

/// A time budget, not a deadline. Include a minute to get to the first
/// station and a minute between lifts. There is no rest after the last set.
struct WorkoutTiming: Equatable {
    static let secondsPerRep = 3
    static let coreSecondsPerRep = 2
    static let changeover = 60
    static let warmupRest = 30
    static let coreRest = 45
    static let heavyRest = 150
    static let minimumRest = 60
    static let maximumRest = 90
    // Reserve a minute per warm-up including plate changes when selecting
    // the lineup. The actual timers and Today estimate use warmupRest.
    static let rampSeconds = (10 + 6 + 4 + 2 + 5 + 4 + 3) * secondsPerRep
        + 4 * minimumRest + 2 * heavyRest + changeover

    /// Reserve a complete barbell ramp before the user has confirmed a load.
    /// Never drop a warm-up or shorten a heavy rest to add another lift.
    static func capacity(minutes: Int, heavy: Int, light: Bool) -> Int {
        let cap: Int
        switch minutes {
        case ...20: cap = 4
        case ...30: cap = 6
        case ...45: cap = 8
        default: cap = 11
        }
        if light { return max(2, cap - 2) }
        let regular = 3 * 10 * secondsPerRep + 2 * minimumRest + changeover
        return min(cap, heavy + max(0, minutes * 60 - heavy * rampSeconds) / regular)
    }

    let workSeconds: Int
    let warmupSeconds: Int
    let setupSeconds: Int
    let restSeconds: Int
    let regularRest: Int
    let warmups: Int
    let workSets: Int
    var seconds: Int { workSeconds + warmupSeconds + setupSeconds + restSeconds }
    var estimatedMinutes: Int { (seconds + 59) / 60 }

    init(lifts: [PlannedLift], minutes: Int) {
        let sets = lifts.flatMap(\.sets)
        warmups = sets.filter(\.isWarmup).count
        workSets = sets.count - warmups
        workSeconds = lifts.reduce(0) { total, lift in
            let perRep = lift.exercise.isCore ? Self.coreSecondsPerRep : Self.secondsPerRep
            return total + lift.sets.filter { !$0.isWarmup }.reduce(0) { $0 + $1.reps * perRep }
        }
        warmupSeconds = lifts.reduce(0) { total, lift in
            let perRep = lift.exercise.isCore ? Self.coreSecondsPerRep : Self.secondsPerRep
            return total + lift.sets.filter(\.isWarmup).reduce(0) { $0 + $1.reps * perRep }
        }
        setupSeconds = lifts.count * Self.changeover
        let heavyBreaks = lifts.filter(\.exercise.heavy).reduce(0) { $0 + max(0, $1.workingSets - 1) }
        let coreBreaks = lifts.filter(\.exercise.isCore).reduce(0) { $0 + max(0, $1.workingSets - 1) }
        let otherBreaks = lifts.filter { !$0.exercise.heavy && !$0.exercise.isCore }.reduce(0) { $0 + max(0, $1.workingSets - 1) }
        let fixedRest = warmups * Self.warmupRest + heavyBreaks * Self.heavyRest + coreBreaks * Self.coreRest
        let available = minutes * 60 - setupSeconds - warmupSeconds - workSeconds - fixedRest
        // Put spare time into rest in five-second steps. Edited or replayed
        // plans can run over the budget. Surface that instead of cutting rest.
        let perBreak = available / max(1, otherBreaks) / 5 * 5
        regularRest = min(Self.maximumRest, max(Self.minimumRest, perBreak))
        restSeconds = fixedRest + otherBreaks * regularRest
    }

    func rest(after set: Int, in lift: PlannedLift) -> Int {
        if set + 1 == lift.sets.count { return Self.changeover }
        if lift.sets[set].isWarmup { return Self.warmupRest }
        if lift.exercise.isCore { return Self.coreRest }
        return lift.exercise.heavy ? Self.heavyRest : regularRest
    }
}

extension WorkoutPlan {
    var timing: WorkoutTiming { WorkoutTiming(lifts: lifts, minutes: minutes) }
}

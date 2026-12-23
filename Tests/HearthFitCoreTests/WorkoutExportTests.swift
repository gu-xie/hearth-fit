import Foundation
import Testing
@testable import HearthFitCore

private func makeUTCCalendar() -> Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(secondsFromGMT: 0)!
    return calendar
}

private func makeFullGym(name: String = "Secret Private Gym Name", unit: WeightUnit = .lb) -> Gym {
    var gym = Gym(name: name, equipment: Set(Equipment.allCases), unit: unit)
    if unit == .lb {
        gym.setInventory(LoadRange(minimum: 45, increment: 5, maximum: 405), for: .barbell)
        gym.setInventory(LoadRange(minimum: 5, increment: 5, maximum: 100), for: .dumbbells)
    } else {
        gym.setInventory(LoadRange(minimum: 20, increment: 2.5, maximum: 180), for: .barbell)
        gym.setInventory(LoadRange(minimum: 2.5, increment: 2.5, maximum: 50), for: .dumbbells)
    }
    return gym
}

private func buildCompletedSession(
    gym: Gym,
    split: Split = .push,
    minutes: Int = 45,
    lifts: [PlannedLift],
    startedAt: Date,
    durationSeconds: TimeInterval,
    effortBySet: [Int?] = [],
    review: WorkoutReview? = nil
) throws -> TrainingSession {
    let plan = WorkoutPlan(gym: gym, split: split, minutes: minutes, lifts: lifts, isReplay: true)
    var session = try TrainingSession(plan: plan, startedAt: startedAt)
    var idx = 0
    while let pos = session.next {
        let effort = idx < effortBySet.count ? effortBySet[idx] : nil
        try session.record(
            pos,
            load: pos.target.load,
            reps: pos.target.reps,
            effort: effort,
            at: startedAt.addingTimeInterval(Double(idx + 1) * 60)
        )
        idx += 1
    }
    try session.finish(at: startedAt.addingTimeInterval(durationSeconds))
    session.review = review
    return session
}

@Test func allExercisesHaveNonEmptyBevelCanonicalNames() {
    #expect(Exercise.allCases.count == 100)
    for exercise in Exercise.allCases {
        let name = exercise.bevelCanonicalName.trimmingCharacters(in: .whitespacesAndNewlines)
        #expect(!name.isEmpty, "Missing Bevel canonical name for \(exercise.rawValue)")
    }
    // Spot-check key disambiguations
    #expect(Exercise.benchPress.bevelCanonicalName == "Barbell Bench Press")
    #expect(Exercise.overheadPress.bevelCanonicalName == "Barbell Overhead Press")
    #expect(Exercise.floorPress.bevelCanonicalName == "Dumbbell Floor Press")
    #expect(Exercise.gobletSquat.bevelCanonicalName == "Dumbbell Goblet Squat")
    #expect(Exercise.kettlebellSquat.bevelCanonicalName == "Kettlebell Goblet Squat")
    #expect(Exercise.dumbbellHinge.bevelCanonicalName == "Dumbbell Romanian Deadlift")
    #expect(Exercise.singleLegHinge.bevelCanonicalName == "Single-Leg Romanian Deadlift")
    #expect(Exercise.cablePushdown.bevelCanonicalName == "Cable Triceps Pushdown")
    #expect(Exercise.bandPullApart.bevelCanonicalName == "Resistance Band Pull-Apart")
    #expect(Exercise.plankUpDown.bevelCanonicalName == "Plank Up-Down")
    #expect(Exercise.closeGripBenchPress.bevelCanonicalName == "Close-Grip Barbell Bench Press")
    #expect(Exercise.frontSquat.bevelCanonicalName == "Barbell Front Squat")
    #expect(Exercise.barbellRDL.bevelCanonicalName == "Barbell Romanian Deadlift")
    #expect(Exercise.barbellHipThrust.bevelCanonicalName == "Barbell Hip Thrust")
    #expect(Exercise.bandPallofPress.bevelCanonicalName == "Resistance Band Pallof Press")
    #expect(Exercise.hangingKneeRaise.bevelCanonicalName == "Hanging Knee Raise")
    #expect(Exercise.facePull.bevelCanonicalName == "Cable Face Pull")
    #expect(Exercise.kettlebellRow.bevelCanonicalName == "Single-Arm Kettlebell Row")
}

@Test func sessionExportFormatsWarmupsRPEPerHandSupersetsWeightedBWCoreAndVolume() throws {
    let calendar = makeUTCCalendar()
    let gym = makeFullGym(name: "Iron Garage", unit: .lb)
    let supersetID = UUID()

    // Dec 20, 2026 12:00:00 UTC
    var components = DateComponents()
    components.year = 2026
    components.month = 12
    components.day = 20
    components.hour = 12
    let start = try #require(calendar.date(from: components))

    let lifts: [PlannedLift] = [
        PlannedLift(
            exercise: .benchPress,
            sets: [
                SetTarget(load: 45, reps: 8, isWarmup: true),
                SetTarget(load: 135, reps: 8, isWarmup: false),
                SetTarget(load: 135, reps: 8, isWarmup: false)
            ]
        ),
        PlannedLift(
            exercise: .lateralRaise,
            sets: [SetTarget(load: 15, reps: 12, isWarmup: false)],
            supersetID: supersetID
        ),
        PlannedLift(
            exercise: .cablePushdown,
            sets: [SetTarget(load: 40, reps: 12, isWarmup: false)],
            supersetID: supersetID
        ),
        PlannedLift(
            exercise: .pullUp,
            sets: [SetTarget(load: 25, reps: 8, isWarmup: false)]
        ),
        PlannedLift(
            exercise: .plankUpDown,
            sets: [SetTarget(load: 0, reps: 20, isWarmup: false)]
        )
    ]

    // Ordered slot order:
    // 0: bench warmup (nil)
    // 1: bench work 1 (RIR 2 -> RPE 8)
    // 2: bench work 2 (RIR 0 -> RPE 10)
    // 3: lateralRaise work 1 (RIR 3 -> RPE 7)
    // 4: cablePushdown work 1 (nil)
    // 5: pullUp work 1 (RIR 4 -> RPE 6)
    // 6: plankUpDown work 1 (nil)
    let session = try buildCompletedSession(
        gym: gym,
        split: .push,
        lifts: lifts,
        startedAt: start,
        durationSeconds: 34 * 60,
        effortBySet: [nil, 2, 0, 3, nil, 4, nil]
    )

    let doc = WorkoutExportFormatter.format(
        session: session,
        options: .init(includeWarmups: true, includeRPE: true),
        calendar: calendar
    )

    #expect(doc.title == "Push Workout — Hearth Fit")
    #expect(doc.subtitle == "Dec 20, 2026 · 34 min")
    #expect(doc.exerciseCount == 5)
    #expect(doc.workingSetCount == 6)

    // Volume:
    // Bench working: 135 * 8 * 2 = 2160
    // Lateral raise (perHand): 15 * 2 * 12 = 360
    // Cable pushdown: 40 * 12 = 480
    // Weighted pull-up added load: 25 * 8 = 200
    // Plank up-down: 0
    // Total = 3200 lb
    #expect(doc.totalVolumeDisplay == "3,200 lb")

    #expect(doc.entries[0].label == "1")
    #expect(doc.entries[0].canonicalName == "Barbell Bench Press")
    #expect(doc.entries[0].sets[0].isWarmup)
    #expect(doc.entries[0].sets[0].index == 1)
    #expect(doc.entries[0].sets[1].rpe == 8)
    #expect(doc.entries[0].sets[2].rpe == 10)

    #expect(doc.entries[1].label == "2A")
    #expect(doc.entries[1].supersetPartnerLabel == "Superset with 2B")
    #expect(doc.entries[1].sets[0].loadDisplay == "15 lb each")
    #expect(doc.entries[1].sets[0].rpe == 7)

    #expect(doc.entries[2].label == "2B")
    #expect(doc.entries[2].supersetPartnerLabel == "Superset with 2A")
    #expect(doc.entries[2].sets[0].loadDisplay == "40 lb")
    #expect(doc.entries[2].sets[0].rpe == nil)

    #expect(doc.entries[3].label == "3")
    #expect(doc.entries[3].sets[0].loadDisplay == "Bodyweight + 25 lb")
    #expect(doc.entries[3].sets[0].rpe == 6)

    #expect(doc.entries[4].label == "4")
    #expect(doc.entries[4].isCore)
    #expect(doc.entries[4].sets[0].loadDisplay == "Bodyweight")

    let text = doc.plainText
    #expect(text.contains("Push Workout — Hearth Fit (34 min)"))
    #expect(text.contains("Dec 20, 2026"))
    #expect(text.contains("1. Barbell Bench Press"))
    #expect(text.contains("   - Warm-up 1: 45 lb × 8"))
    #expect(text.contains("   - Set 1: 135 lb × 8 (RPE 8)"))
    #expect(text.contains("   - Set 2: 135 lb × 8 (RPE 10)"))
    #expect(text.contains("2A. Dumbbell Lateral Raise (Superset with 2B)"))
    #expect(text.contains("   - Set 1: 15 lb each × 12 (RPE 7)"))
    #expect(text.contains("2B. Cable Triceps Pushdown (Superset with 2A)"))
    #expect(text.contains("   - Set 1: 40 lb × 12"))
    #expect(text.contains("3. Pull-Up"))
    #expect(text.contains("   - Set 1: Bodyweight + 25 lb × 8 (RPE 6)"))
    #expect(text.contains("4. Plank Up-Down (Core)"))
    #expect(text.contains("   - Set 1: Bodyweight × 20 reps"))
    #expect(text.contains("Summary: 6 working sets · 5 exercises · 3,200 lb total volume"))

    // Verify includeRPE: false strips RPE tags
    let noRPEDoc = WorkoutExportFormatter.format(
        session: session,
        options: .init(includeWarmups: true, includeRPE: false),
        calendar: calendar
    )
    #expect(!noRPEDoc.plainText.contains("RPE"))
    #expect(noRPEDoc.entries.flatMap(\.sets).allSatisfy { $0.rpe == nil })
}

@Test func includeWarmupsFalseExcludesWarmupsAndSkipsWarmupOnlyExercises() throws {
    let calendar = makeUTCCalendar()
    let gym = makeFullGym(unit: .lb)
    let start = Date(timeIntervalSince1970: 1_797_768_000)
    let supersetID = UUID()

    let lifts: [PlannedLift] = [
        PlannedLift(
            exercise: .backSquat,
            sets: [
                SetTarget(load: 45, reps: 10, isWarmup: true),
                SetTarget(load: 135, reps: 5, isWarmup: false)
            ]
        ),
        PlannedLift(
            exercise: .benchPress,
            sets: [SetTarget(load: 45, reps: 8, isWarmup: true)],
            supersetID: supersetID
        ),
        PlannedLift(
            exercise: .barbellRow,
            sets: [SetTarget(load: 95, reps: 8, isWarmup: false)],
            supersetID: supersetID
        )
    ]

    let session = try buildCompletedSession(
        gym: gym,
        split: .full,
        lifts: lifts,
        startedAt: start,
        durationSeconds: 20 * 60
    )

    let doc = WorkoutExportFormatter.format(
        session: session,
        options: .init(includeWarmups: false, includeRPE: true),
        calendar: calendar
    )

    #expect(doc.exerciseCount == 2)
    #expect(doc.workingSetCount == 2)
    #expect(doc.entries.map(\.canonicalName) == ["Barbell Back Squat", "Barbell Row"])
    #expect(doc.entries[0].label == "1")
    // Since benchPress was warmup-only and dropped, barbellRow has no active partner and gets a plain number.
    #expect(doc.entries[1].label == "2")
    #expect(doc.entries[1].supersetPartnerLabel == nil)
    #expect(!doc.plainText.contains("Warm-up"))
    #expect(!doc.plainText.contains("Barbell Bench Press"))
}

@Test func privacyInvariantExcludesGymNameAndPrivateReviewNotes() throws {
    let calendar = makeUTCCalendar()
    let secretGym = "Downtown Secret Basement Gym"
    let secretNotes = "Left shoulder felt pinchy after meeting Alice at 5pm"
    let gym = makeFullGym(name: secretGym, unit: .lb)
    let start = Date(timeIntervalSince1970: 1_797_768_000)

    let review = WorkoutReview(split: .push, effort: 8, notes: secretNotes)
    let session = try buildCompletedSession(
        gym: gym,
        split: .push,
        lifts: [PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 15)])],
        startedAt: start,
        durationSeconds: 12 * 60,
        review: review
    )

    let sessionDoc = WorkoutExportFormatter.format(session: session, calendar: calendar)
    #expect(!sessionDoc.plainText.contains(secretGym))
    #expect(!sessionDoc.plainText.contains(secretNotes))
    #expect(!sessionDoc.title.contains(secretGym))
    #expect(!sessionDoc.subtitle.contains(secretGym))

    let routine = SavedRoutine.from(
        name: "Travel Body",
        session: session
    )
    let routineDoc = WorkoutExportFormatter.format(routine: routine, gym: gym)
    #expect(!routineDoc.plainText.contains(secretGym))
    #expect(!routineDoc.plainText.contains(secretNotes))

    let plan = WorkoutPlan(
        gym: gym,
        split: .push,
        minutes: 30,
        lifts: [PlannedLift(exercise: .pushUp, sets: [SetTarget(load: 0, reps: 12)])]
    )
    let planDoc = WorkoutExportFormatter.format(plan: plan)
    #expect(!planDoc.plainText.contains(secretGym))
}

@Test func savedRoutineAndWorkoutPlanExportSupportKgAndSupersets() {
    let supersetID = UUID()
    let gymKg = makeFullGym(name: "Metric Gym", unit: .kg)

    let routine = SavedRoutine(
        name: "Upper Body",
        split: .upper,
        minutes: 45,
        unit: .kg,
        sourceGymName: "Metric Gym",
        lifts: [
            SavedRoutineLift(
                exercise: .overheadPress,
                sets: [
                    SetTarget(load: 20, reps: 8, isWarmup: true),
                    SetTarget(load: 50, reps: 6, isWarmup: false)
                ]
            ),
            SavedRoutineLift(
                exercise: .dumbbellRow,
                sets: [SetTarget(load: 20, reps: 10, isWarmup: false)],
                supersetID: supersetID
            ),
            SavedRoutineLift(
                exercise: .bandPullApart,
                sets: [SetTarget(load: 0, reps: 15, isWarmup: false)],
                supersetID: supersetID
            )
        ]
    )

    let routineDoc = WorkoutExportFormatter.format(routine: routine, gym: gymKg)
    #expect(routineDoc.title == "Upper Body Routine — Hearth Fit")
    #expect(routineDoc.subtitle == "Saved routine · 45 min")
    #expect(routineDoc.exerciseCount == 3)
    #expect(routineDoc.workingSetCount == 3)
    // OHP: 50 * 6 = 300. DB Row (perHand): 20 * 2 * 10 = 400. Band: 0. Total = 700 kg
    #expect(routineDoc.totalVolumeDisplay == "700 kg")
    #expect(routineDoc.plainText.contains("2A. Dumbbell Row (Superset with 2B)"))
    #expect(routineDoc.plainText.contains("20 kg each × 10"))
    #expect(routineDoc.plainText.contains("2B. Resistance Band Pull-Apart (Superset with 2A)"))
    #expect(routineDoc.plainText.contains("Resistance band × 15 reps"))
    #expect(!routineDoc.plainText.contains("Metric Gym"))

    // Bodyweight-only plan omits total volume
    let plan = WorkoutPlan(
        gym: Gym(name: "Park", equipment: [], unit: .kg),
        split: .full,
        minutes: 20,
        lifts: [
            PlannedLift(exercise: .squat, sets: [SetTarget(load: 0, reps: 1)]),
            PlannedLift(exercise: .birdDog, sets: [SetTarget(load: 0, reps: 12)])
        ]
    )
    let planDoc = WorkoutExportFormatter.format(plan: plan, title: "Morning Mobility")
    #expect(planDoc.title == "Morning Mobility — Hearth Fit")
    #expect(planDoc.subtitle == "Planned routine · 20 min")
    #expect(planDoc.totalVolumeDisplay == nil)
    #expect(planDoc.plainText.contains("1. Bodyweight Squat"))
    #expect(planDoc.plainText.contains("Bodyweight × 1 rep"))
    #expect(planDoc.plainText.contains("2. Bird Dog (Core)"))
    #expect(planDoc.plainText.contains("Bodyweight × 12 reps"))
    #expect(!planDoc.plainText.contains("total volume"))
}

@Test func planExportShowsWeightTBDAndExcludesUnresolvedLiftFromVolume() {
    var hotelGym = Gym(name: "Hotel Gym", equipment: [.dumbbells], unit: .lb)
    hotelGym.setInventory(LoadRange(minimum: 25, increment: 5, maximum: 60), for: .dumbbells)

    let plan = WorkoutPlan(
        gym: hotelGym,
        split: .push,
        minutes: 30,
        lifts: [
            // Confirmed dumbbell floor press: 40 lb each × 2 × 8 × 2 sets = 1,280 lb
            PlannedLift(
                exercise: .floorPress,
                sets: [
                    SetTarget(load: 40, reps: 8, isWarmup: false),
                    SetTarget(load: 40, reps: 8, isWarmup: false)
                ]
            ),
            // Unresolved lateral raise carrying destination gym's placeholder 25 lb minimum
            PlannedLift(
                exercise: .lateralRaise,
                sets: [
                    SetTarget(load: 25, reps: 12, isWarmup: false)
                ]
            )
        ]
    )

    let doc = WorkoutExportFormatter.format(
        plan: plan,
        title: "Hotel Push",
        unresolved: [.lateralRaise]
    )

    #expect(doc.totalVolumeDisplay == "1,280 lb")
    #expect(doc.entries[0].sets.allSatisfy { $0.loadDisplay == "40 lb each" })
    #expect(doc.entries[1].sets.allSatisfy { $0.loadDisplay == "Weight TBD" })
    #expect(doc.plainText.contains("   - Set 1: Weight TBD × 12"))
    #expect(!doc.plainText.contains("25 lb"))
    #expect(doc.plainText.contains("Summary: 3 working sets · 2 exercises · 1,280 lb total volume"))
}

@Test func savedRoutineExportShowsWeightTBDForUnconfirmedLifts() {
    let routine = SavedRoutine(
        name: "Bench Day",
        split: .push,
        minutes: 30,
        unit: .lb,
        lifts: [
            SavedRoutineLift(
                exercise: .benchPress,
                sets: [
                    SetTarget(load: 0, reps: 5, isWarmup: false),
                    SetTarget(load: 0, reps: 5, isWarmup: false)
                ],
                weightUnconfirmed: true
            ),
            SavedRoutineLift(
                exercise: .floorPress,
                sets: [
                    SetTarget(load: 40, reps: 8, isWarmup: false)
                ]
            )
        ]
    )
    let emptyGym = Gym(name: "Bodyweight", equipment: [], unit: .lb)
    let doc = WorkoutExportFormatter.format(routine: routine, gym: emptyGym)

    #expect(doc.entries[0].sets.allSatisfy { $0.loadDisplay == "Weight TBD" })
    #expect(doc.plainText.contains("   - Set 1: Weight TBD × 5"))
    #expect(!doc.plainText.contains(": 0 lb"))
    #expect(doc.totalVolumeDisplay == "640 lb")
}

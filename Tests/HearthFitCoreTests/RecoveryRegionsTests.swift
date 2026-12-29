import Foundation
import Testing

@testable import HearthFitCore

#if canImport(ImageIO)
    import CoreGraphics
    import ImageIO
#endif

private let recoveryFolder = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .appending(path: "HearthFit/Recovery", directoryHint: .isDirectory)

private let atlases = RecoverySide.allCases.flatMap { side in
    ([nil] + StrengthProfile.Sex.allCases.map(Optional.some)).map { RecoveryAtlas(side: side, sex: $0) }
}

private let coreFinishers: [Exercise] = [
    .plankUpDown, .birdDog, .swimmer, .crunch, .bicycleCrunch, .deadBug, .lyingLegRaise,
    .vUp, .russianTwist, .plankShoulderTap, .sidePlankDip, .mountainClimber,
    .hangingKneeRaise, .bandPallofPress
]

@Test(arguments: coreFinishers)
func coreWorkTracksIndependentlyAcrossLoggingUndoAndRestore(_ exercise: Exercise) throws {
    let now = Date(timeIntervalSince1970: 1_774_000_000)
    var log = TrainingLog()
    let gym = Gym(name: "Test gym", equipment: Set(Equipment.allCases))
    try log.saveGym(gym)
    log.chooseMethod(.pushPullLegs)
    log.weeklyGoal = [.push: 9, .pull: 11, .legs: 13]
    let work = SetTarget(load: 0, reps: 15)
    let lift = PlannedLift(exercise: exercise, sets: [SetTarget(load: 0, reps: 5, isWarmup: true), work])
    let plan = WorkoutPlan(gym: gym, split: .push, minutes: 20, lifts: [lift], isCustom: true)
    try log.begin(plan, at: now.addingTimeInterval(-60))
    log.setRecoveryOverride(35, for: .core, at: now.addingTimeInterval(-50))
    log.setRecoveryOverride(63, for: .back, at: now.addingTimeInterval(-50))
    let warmup = try #require(log.active?.next)
    try log.record(warmup, load: 0, reps: 5, at: now.addingTimeInterval(-30))
    #expect(log.recovery(at: now) == [.core: 35, .back: 63])
    let position = try #require(log.active?.next)
    try log.record(position, load: 0, reps: 15, effort: 2, at: now)
    #expect(log.recovery(at: now) == [.core: 92, .back: 63])
    #expect(log.activeRecoveryOverride(for: .core, at: now) == nil)
    try log.undo()
    #expect(log.recovery(at: now) == [.core: 35, .back: 63])
    try log.record(try #require(log.active?.next), load: 0, reps: 15, effort: 2, at: now)
    try log.end(at: now)
    let saved = try LocalLog.decode(JSONEncoder().encode(log))
    #expect(saved.recovery(at: now) == [.core: 92, .back: 63])
    #expect(saved.recovery(at: now.addingTimeInterval(24 * 3600))[.core] == 96)
    #expect(saved.recovery(at: now.addingTimeInterval(48 * 3600)) == [.core: 100])
    #expect(saved.nextDay == .push)
    #expect(saved.weeklyGoal == log.weeklyGoal)
    let week = TrainingWeek(log: saved, at: now)
    #expect(week.totals == [.core: 1])
    #expect(week.credited == 0 && week.target == 33)
    let session = try #require(saved.history.first)
    #expect(JournalWorkout.local(session).matches("core"))
    #expect(!JournalWorkout.local(session).matches("Back"))
    let prefill = WorkoutReview.prefill(for: session)
    #expect(prefill.muscles == [.core] && prefill.trainingFocus == nil)
}

@Test func coreRecoveryRespectsCheckInsAndSurvivesProfileChanges() throws {
    #expect(Set(Exercise.allCases.filter(\.isCore)) == Set(coreFinishers))
    #expect(Set(Muscle.allCases.map(\.group)) == Set(TrainingGroup.allCases))
    #expect(WorkoutReview(customMuscles: [.core, .chest]).trainingFocus == .push)
    let now = Date(timeIntervalSince1970: 1_774_000_000)
    var log = TrainingLog()
    let gym = Gym(name: "Test gym", equipment: [])
    try log.saveGym(gym)
    let lifts = [Exercise.pushUp, .crunch].map { PlannedLift(exercise: $0, sets: [SetTarget(load: 0, reps: 15)]) }
    let plan = WorkoutPlan(gym: gym, split: .push, minutes: 20, lifts: lifts, isCustom: true)
    try log.begin(plan, at: now)
    for _ in lifts {
        let next = try #require(log.active?.next)
        try log.record(next, load: 0, reps: 15, at: now)
    }
    try log.end(at: now)
    // Existing v1 logs contain the exercise identifiers, without a Core field.
    let data = try JSONEncoder().encode(log)
    #expect(!String(decoding: data, as: UTF8.self).contains("\"Core\""))
    log = try LocalLog.decode(data)
    #expect(log.recovery(at: now) == [.chest: 92, .core: 92])
    let session = try #require(log.history.first)
    #expect(WorkoutReview.prefill(for: session).split == .push)
    try log.setReview(WorkoutReview(feelings: [.core: .sore]), for: session.id)
    for sex: StrengthProfile.Sex? in [.female, .male, nil] {
        log.strengthProfile = StrengthProfile(sex: sex)
        let restored = try LocalLog.decode(JSONEncoder().encode(log))
        #expect(restored.recovery(at: now) == [.core: 60, .chest: 92])
        #expect(restored.recentFeelings(at: now, including: []) == [.core: .sore])
    }
    try log.setReview(WorkoutReview(feelings: [.core: .fine]), for: session.id)
    #expect(log.recovery(at: now) == [.core: 100, .chest: 92])
    #expect(log.recentFeelings(at: now.addingTimeInterval(48 * 3600), including: []).isEmpty)
}

@Test func journalCanClassifyCoreWithoutAssigningASplit() {
    let now = Date(timeIntervalSince1970: 1_774_000_000)
    let workout = HealthWorkout(
        id: UUID(), title: "Test", activity: .strength, source: "Fixture",
        startedAt: now.addingTimeInterval(-3600), endedAt: now, duration: 3600,
        review: WorkoutReview(customMuscles: [.core]))
    #expect(workout.muscles == [.core])
    #expect(TrainingLog().recovery(at: now, including: [workout]) == [.core: 76])
}

@Test func importedCoreTrainingCountsOnceAndOnlyMatchesLoggedCoreWork() throws {
    let end = Date(timeIntervalSince1970: 1_774_000_000)
    let start = end.addingTimeInterval(-1800)
    let gym = Gym(name: "Bodyweight", equipment: [])
    func local(_ exercise: Exercise, warmup: Bool = false) throws -> TrainingLog {
        var log = TrainingLog()
        try log.saveGym(gym)
        log.chooseMethod(.pushPullLegs)
        let set = SetTarget(load: 0, reps: 12, isWarmup: warmup)
        let lift = PlannedLift(exercise: exercise, sets: [set])
        try log.begin(WorkoutPlan(gym: gym, split: .push, minutes: 30, lifts: [lift], isCustom: true), at: start)
        try log.record(try #require(log.active?.next), load: 0, reps: 12, at: end)
        try log.end(at: end)
        return log
    }

    var imported = HealthWorkout(
        id: UUID(), title: "Core training", activity: .core, source: "Fixture",
        startedAt: start, endedAt: end, duration: 1800)
    #expect(imported.muscles == [.core])
    #expect(TrainingLog().recovery(at: end, including: [imported]) == [.core: 88])
    #expect(TrainingLog().recovery(at: end.addingTimeInterval(86400), including: [imported]) == [.core: 94])
    #expect(TrainingLog().recovery(at: end.addingTimeInterval(2 * 86400), including: [imported]).isEmpty)

    let core = try local(.crunch)
    let match = HealthMatches(sessions: core.history, imports: [imported])
    #expect(match.standalone.isEmpty && match.linked[core.history[0].id] == imported)
    #expect(core.recovery(at: end, including: [imported]) == [.core: 92])
    let warmup = try local(.crunch, warmup: true)
    #expect(warmup.recovery(at: end, including: [imported]) == [.core: 88])
    let chest = try local(.pushUp)
    #expect(chest.recovery(at: end, including: [imported]) == [.chest: 92, .core: 88])
    imported.review = WorkoutReview(feelings: [.core: .sore])
    #expect(core.recovery(at: end, including: [imported]) == [.core: 60])
    imported.review = WorkoutReview(customMuscles: [.back])
    #expect(TrainingLog().recovery(at: end, including: [imported]) == [.back: 88])

    let earlier = HealthWorkout(
        id: UUID(), title: "Strength", activity: .strength, source: "Fixture",
        startedAt: start.addingTimeInterval(-7200), endedAt: start.addingTimeInterval(-3600),
        duration: 3600, review: WorkoutReview(split: .push))
    // Core-only work must not erase a prior day's recommendation. A later
    // regular lifting session still takes precedence.
    #expect(core.reviewedRotation(for: .pushPullLegs, at: end, including: [earlier])?.next == .pull)
    #expect(chest.reviewedRotation(for: .pushPullLegs, at: end, including: [earlier]) == nil)
}

@Test func anatomyCoversAllTrackedMusclesWithMatchingTransparentLayers() throws {
    let regions = RecoverySide.allCases.flatMap(\.groups)
    #expect(Set(regions) == Set(Muscle.allCases))
    #expect(Set(RecoverySide.front.groups).intersection(RecoverySide.back.groups) == [.shoulders])
    var expected = Set<String>()
    var images = Set<Data>()
    for atlas in atlases {
        let names = [atlas.filename()] + atlas.side.groups.map { atlas.filename($0) }
        #expect(expected.isDisjoint(with: names))
        expected.formUnion(names)
        for name in names {
            let data = try Data(contentsOf: recoveryFolder.appending(path: name))
            #expect(images.insert(data).inserted, "\(name) should be rendered for its own model and side")
            try #require(data.count > 25)
            #expect(data.starts(with: [137, 80, 78, 71, 13, 10, 26, 10]))
            #expect(data[25] == 6, "\(name) must be RGBA")
            let width = data[16..<20].reduce(0) { $0 * 256 + Int($1) }
            let height = data[20..<24].reduce(0) { $0 * 256 + Int($1) }
            #expect(width == 600 && height == 1_200, "\(name) must line up with the neutral figure")
        }
    }
    let files = try FileManager.default.contentsOfDirectory(atPath: recoveryFolder.path)
    #expect(Set(files.filter { !$0.hasPrefix(".") }) == expected)
}

@Test func sortingRecoveryKeepsZeroDistinctFromNoEstimateAndUsesStableTies() {
    let levels: [Muscle: Int] = [.glutes: 62, .back: 62, .shoulders: 0, .core: 38, .calves: 100]
    let latest: [Muscle: Date] = [
        .chest: Date(timeIntervalSince1970: 20), .quads: Date(timeIntervalSince1970: 30),
        .core: Date(timeIntervalSince1970: 40)
    ]
    #expect(RecoveryOrder.group.sorted(levels: levels, latest: latest) == Muscle.allCases)
    #expect(
        RecoveryOrder.lowest.sorted(levels: levels, latest: latest)
            == [.shoulders, .core, .back, .glutes, .calves, .chest, .triceps, .biceps, .quads, .hamstrings])
    #expect(
        RecoveryOrder.recent.sorted(levels: levels, latest: latest)
            == [.core, .quads, .chest, .shoulders, .triceps, .back, .biceps, .glutes, .hamstrings, .calves])
    for order in RecoveryOrder.allCases {
        #expect(order.sorted(levels: [:], latest: [:]) == Muscle.allCases)
    }
}

#if canImport(ImageIO)
    private func layer(_ muscle: Muscle?, on atlas: RecoveryAtlas) -> CGImage? {
        let url = recoveryFolder.appending(path: atlas.filename(muscle))
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return CGImageSourceCreateImageAtIndex(source, 0, nil)
    }

    private func rgba(_ muscle: Muscle?, on atlas: RecoveryAtlas, width: Int, height: Int) throws -> [UInt8] {
        let image = try #require(layer(muscle, on: atlas))
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        try pixels.withUnsafeMutableBytes { bytes in
            let context = try #require(
                CGContext(
                    data: bytes.baseAddress, width: width, height: height, bitsPerComponent: 8,
                    bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
                    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue
                ))
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        }
        return pixels
    }

    @Test(arguments: atlases.filter { $0.side == .front })
    func coreCoversAbsAndBothObliques(_ atlas: RecoveryAtlas) throws {
        // Taps have padding. Check the artwork itself, following the waist of
        // each figure from its center outwards so the arms stay out of scope.
        let width = 600
        let height = width * 2
        let body = try rgba(nil, on: atlas, width: width, height: height)
        let core = try rgba(.core, on: atlas, width: width, height: height)
        for row in (height * 34 / 100)...(height * 38 / 100) {
            func alpha(_ column: Int) -> Int { 4 * (row * width + column) + 3 }
            var left = width / 2
            var right = width / 2
            while left > 0 && body[alpha(left - 1)] >= 220 { left -= 1 }
            while right + 1 < width && body[alpha(right + 1)] >= 220 { right += 1 }
            try #require(right - left > width / 6)
            // Ignore the antialiased edge. The obliques need full tint,
            // while the central abdominal grooves retain some shading.
            let waist = ((left + 4)...(right - 4)).map { core[alpha($0)] }
            #expect(waist.allSatisfy { $0 > 100 })
            #expect(waist.prefix(8).allSatisfy { $0 > 220 })
            #expect(waist.suffix(8).allSatisfy { $0 > 220 })
        }
    }

    @Test(arguments: atlases)
    func independentlyColoredMusclesHaveDistinctRegions(_ atlas: RecoveryAtlas) throws {
        // Soft edges may touch. Two estimates must never both dominate
        // the same pixel, or the drawing order will change the result.
        let width = 600
        let height = 1200
        var occupied = [Bool](repeating: false, count: width * height)
        for muscle in atlas.side.groups {
            let pixels = try rgba(muscle, on: atlas, width: width, height: height)
            var overlap = 0
            var coverage = 0
            for i in occupied.indices where pixels[4 * i + 3] > 127 {
                if occupied[i] { overlap += 1 }
                occupied[i] = true
                coverage += 1
            }
            #expect(coverage > 0, "Empty layer for \(muscle)")
            #expect(overlap == 0, "Overlapping layer for \(muscle)")
        }
    }

    @Test(arguments: atlases)
    func anatomyHitTestsFollowRealMasksOnBothLimbs(_ atlas: RecoveryAtlas) throws {
        let side = atlas.side
        let inset: CGFloat =
            switch atlas.sex {
            case .male: 0
            case nil: 0.016
            case .female: 0.032
            }
        let points: [(Muscle, CGFloat, CGFloat)] =
            switch side {
            case .front:
                [
                    (.chest, 0.40, 0.23), (.shoulders, 0.26 + inset, 0.21), (.biceps, 0.23 + inset, 0.30),
                    (.core, 0.45, 0.36), (.core, 0.40, 0.35), (.quads, 0.38, 0.56)
                ]
            case .back:
                [
                    (.back, 0.40, 0.27), (.shoulders, 0.26 + inset, 0.22), (.triceps, 0.23 + inset, 0.29),
                    (.glutes, 0.40, 0.47), (.hamstrings, 0.39, 0.58), (.calves, 0.36, 0.79)
                ]
            }
        let map = MuscleHitMap(side: side) { layer($0, on: atlas) }
        #expect(Set(points.map { $0.0 }) == Set(side.groups))
        for width: CGFloat in [115, 146, 205, 300, 360] {
            let size = CGSize(width: width, height: width * 2)
            func tap(_ x: CGFloat, _ y: CGFloat) -> Muscle? {
                map.muscle(at: CGPoint(x: x * size.width, y: y * size.height), in: size)
            }
            for (muscle, x, y) in points {
                for column in [x, 1 - x] {
                    #expect(tap(column, y) == muscle, "\(muscle) at \(column), \(y) in \(size)")
                }
            }
            let background = [
                (0.50, 0.07), (0.02, 0.02), (0.50, 0.74), (0.50, 0.80),
                (0.50, 0.86), (0.90, 0.80), (-1.0, 0.5)
            ]
            for (x, y) in background {
                let hit = tap(x, y)
                #expect(hit == nil, "Unexpected tap at \(x), \(y) on \(atlas.filename()) at \(size)")
            }
            // Midline taps should select the surrounding paired muscles.
            #expect(tap(0.245 + inset, 0.221) == .shoulders)
            #expect(tap(0.245 + inset, 0.29) == (side == .front ? .biceps : .triceps))
            if side == .front {
                #expect(tap(0.50, 0.23) == .chest)
                #expect(tap(0.50, 0.37) == .core)
                #expect(tap(0.50, 0.41) == .core)
            } else {
                #expect(tap(0.50, 0.275) == .back)
                #expect(tap(0.50, 0.47) == .glutes)
            }
        }
        #expect(map.muscle(at: .zero, in: .zero) == nil)
    }
#endif

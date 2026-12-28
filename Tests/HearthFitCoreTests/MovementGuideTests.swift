import Foundation
import Testing
#if canImport(AVFoundation)
    import AVFoundation
#endif
@testable import HearthFitCore

private let mediaDirectory = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .appending(path: "HearthFit/Motion", directoryHint: .isDirectory)

@Test func everyExerciseHasTwoDistinctOfflineAnglesAndAThumbnail() throws {
    let bytes = try Data(contentsOf: mediaDirectory.appending(path: "ExerciseGuides.json"))
    let catalog = try MovementGuide.catalog(from: bytes)
    #expect(Set(catalog.keys) == Set(Exercise.allCases))
    let files = try FileManager.default.contentsOfDirectory(at: mediaDirectory, includingPropertiesForKeys: nil)
    let filenames = Set(files.map(\.lastPathComponent))
    var expected: Set<String> = ["ExerciseGuides.json"]
    for exercise in Exercise.allCases {
        let guide = try #require(catalog[exercise])
        #expect(Set(guide.angles).count == 2)
        #expect(Set(guide.cues).count == 2)
        #expect(Set(guide.phase).count == 2)
        for tracks in guide.tracks {
            for path in tracks {
                let start = try #require(path.first)
                #expect(path.contains { abs($0.x - start.x) > 0.005 || abs($0.y - start.y) > 0.005 })
            }
        }
        let cover = MovementGuide.cover(exercise) + ".png"
        let front = guide.movie(angle: 0) + ".mov"
        let alternate = guide.movie(angle: 1) + ".mov"
        expected.formUnion([cover, front, alternate])
        // Require RGBA (PNG color type 6), not an opaque poster between clips.
        let poster = try Data(contentsOf: mediaDirectory.appending(path: cover))
        #expect(poster.starts(with: [137, 80, 78, 71, 13, 10, 26, 10]) && poster.count > 25 && poster[25] == 6)
        if filenames.contains(front), filenames.contains(alternate) {
            let a = try Data(contentsOf: mediaDirectory.appending(path: front), options: .mappedIfSafe)
            let b = try Data(contentsOf: mediaDirectory.appending(path: alternate), options: .mappedIfSafe)
            #expect(a.count > 0 && b.count > 0 && a != b)
        }
    }
    #expect(filenames.filter { !$0.hasPrefix(".") } == expected)
}

#if canImport(AVFoundation)
    @Test func appleMediaFrameworkCanPlayEveryAngleAtTheExpectedRate() async throws {
        let bytes = try Data(contentsOf: mediaDirectory.appending(path: "ExerciseGuides.json"))
        let guides = try MovementGuide.catalog(from: bytes)
        let clips: [(name: String, url: URL, clock: MovementGuide.Timing)] = guides.values.flatMap { guide in
            guide.angles.indices.map { angle in
                let name = guide.movie(angle: angle) + ".mov"
                return (name, mediaDirectory.appending(path: name), guide.clock)
            }
        }
        let maxConcurrent = 8
        try await withThrowingTaskGroup(of: Void.self) { group in
            for (index, clip) in clips.enumerated() {
                if index >= maxConcurrent { _ = try await group.next() }
                group.addTask {
                    let asset = AVURLAsset(url: clip.url)
                    let (playable, duration, tracks) = try await asset.load(.isPlayable, .duration, .tracks)
                    #expect(playable, "\(clip.name)")
                    #expect(abs(duration.seconds - clip.clock.duration) < 0.001, "\(clip.name)")
                    #expect(tracks.count == 1, "\(clip.name) should be silent")
                    let video = try #require(tracks.first)
                    #expect(video.mediaType == .video)
                    let characteristics = try await video.load(.mediaCharacteristics)
                    #expect(characteristics.contains(.containsAlphaChannel), "\(clip.name) must preserve transparency")
                    let (rate, size, step) = try await video.load(.nominalFrameRate, .naturalSize, .minFrameDuration)
                    // The nominal rate is rounded to Float. Check the actual frame duration exactly.
                    let fps = Float(clip.clock.fps)
                    #expect(abs(rate - fps) <= fps.ulp, "\(clip.name)")
                    #expect(step == CMTime(value: 1, timescale: Int32(clip.clock.fps)), "\(clip.name)")
                    #expect(size == CGSize(width: 960, height: 800), "\(clip.name)")
                }
            }
            try await group.waitForAll()
        }
    }
#endif

@Test func pathsStayClearOfCameraAndTraceButtonsOnSmallScreens() throws {
    let bytes = try Data(contentsOf: mediaDirectory.appending(path: "ExerciseGuides.json"))
    let guides = try MovementGuide.catalog(from: bytes)
    // The two 44-point controls are inset 4 points in the lower corners.
    // Allow 7 more points for the moving marker on a compact 260-point stage.
    let width = 260.0
    for guide in guides.values {
        for tracks in guide.tracks {
            for track in tracks {
                let clear = track.allSatisfy { point in
                    let x = min(point.x, 1 - point.x) * width
                    let y = (1 - point.y) * width / 1.2
                    return hypot(x - 26, y - 26) > 29
                }
                #expect(clear, "\(guide.id.title)")
            }
        }
    }
}

@Test func pathStaysSynchronizedAtRepBoundaries() {
    let sample = MovementGuide.sample(at:)
    #expect(sample(-1) == 0)
    #expect(sample(0) == 0)
    #expect(sample(5.0 / 30) == 0)
    #expect(sample(6.0 / 30) == 1)
    #expect(sample(59.0 / 30) == 54)
    #expect(sample(2) == 54)
    #expect(sample(65.0 / 30) == 54)
    #expect(sample(66.0 / 30) == 53)
    #expect(sample(4) == 0)
    // Both holds precede their phase, including the one at the turn.
    let down = Array(repeating: 0, count: 5) + Array(0...54)
    let up = Array(repeating: 54, count: 5) + Array((0...54).reversed())
    for (frame, pose) in (down + up).enumerated() {
        #expect(sample(Double(frame) / 30) == pose)
    }
}

@Test func malformedGuideCannotSupplyPartialOverlays() throws {
    let missing = Data(#"[{"id":"curl","angles":["Front"],"phase":[],"cues":[],"tracks":[]}]"#.utf8)
    #expect(throws: DecodingError.self) { try MovementGuide.catalog(from: missing) }
    for pair in ["[-1,0]", "[0.3]", "[0,0.4,0]", "[0,1.1]"] {
        #expect(throws: DecodingError.self) {
            try JSONDecoder().decode(MovementGuide.Point.self, from: Data(pair.utf8))
        }
    }
}

@Test func recordedStrokesFollowThePlayingFrameWithoutJoiningOppositeLimbs() throws {
    let bytes = try Data(contentsOf: mediaDirectory.appending(path: "ExerciseGuides.json"))
    let guides = try MovementGuide.catalog(from: bytes)
    let alternating: Set<Exercise> = [
        .bicycleCrunch, .birdDog, .crossBodyCurl, .deadBug, .lateralLunge, .mountainClimber, .plankShoulderTap, .swimmer,
    ]
    #expect(Set(guides.values.filter { $0.clock.frames.count == 4 }.map(\.id)) == alternating)
    for guide in guides.values {
        let clock = guide.clock
        var start = 0
        for (segment, count) in clock.frames.enumerated() {
            let range = start..<(start + count)
            for frame in range {
                let seconds = Double(frame) / Double(clock.fps)
                let position = guide.position(at: seconds)
                #expect(position.cue == segment % 2)
                #expect(position.side == segment / 2 + 1)
                if guide.timing != nil {
                    #expect(position.path == range)
                    #expect(position.path.lowerBound + position.sample == frame)
                } else {
                    #expect(position.sample == MovementGuide.sample(at: seconds))
                }
            }
            start += count
        }
        #expect(guide.position(at: -1).sample == 0)
        let end = guide.position(at: clock.duration)
        #expect(end.segment == clock.frames.count - 1)
        #expect(end.sample == (guide.timing == nil ? 0 : end.path.count - 1))
        if alternating.contains(guide.id) {
            let first = clock.frames[0] - 1
            let second = clock.frames.prefix(3).reduce(0, +) - 1
            for angle in guide.tracks {
                #expect(angle.contains { path in
                    hypot(path[first].x - path[second].x, path[first].y - path[second].y) > 0.01
                }, "\(guide.id) should show two different sides")
            }
        }
    }
}

@Test func cameraSeeksPreserveFrameBoundariesAndSubframeProgress() throws {
    let bytes = try Data(contentsOf: mediaDirectory.appending(path: "ExerciseGuides.json"))
    let guides = try MovementGuide.catalog(from: bytes)
    for exercise in [Exercise.benchPress, .kettlebellRow, .crossBodyCurl, .mountainClimber] {
        let guide = try #require(guides[exercise])
        let clock = guide.clock
        let lastTick = (clock.frameCount - 1) * (600 / clock.fps)
        for tick in 0...lastTick {
            let time = Double(tick) / 600
            #expect(clock.tick(at: time, timescale: 600) == tick)
            #expect(clock.frame(at: time) == tick / (600 / clock.fps))
        }
        #expect(clock.tick(at: -1, timescale: 600) == 0)
        #expect(clock.tick(at: clock.duration, timescale: 600) == lastTick)
    }
}

@Test func recordedTimingRequiresCompletePairsAndMatchingTracks() {
    let timing = MovementGuide.Timing.init(frames:fps:)
    #expect(timing([42, 54], 30).isValid(for: 96))
    #expect(timing([38, 40, 38, 40], 60).isValid(for: 156))
    #expect(!timing([0, 96], 30).isValid(for: 96))
    #expect(!timing([42, 54], 0).isValid(for: 96))
    #expect(!timing([42, 54, 42], 30).isValid(for: 138))
    #expect(!timing([42, 54], 30).isValid(for: 95))
}

@Test func exerciseSearchIncludesEquipmentAndIgnoresHyphens() {
    for lift in Exercise.allCases {
        #expect(lift.matchesLibrarySearch(lift.title))
        #expect(lift.matchesLibrarySearch(lift.muscle.rawValue))
        #expect(lift.matchesLibrarySearch(lift.equipmentLabel))
        for gear in lift.gear { #expect(lift.matchesLibrarySearch(gear.label)) }
    }
    #expect(Exercise.wallPushUp.matchesLibrarySearch(" Wall push up "))
    #expect(Exercise.pullUp.matchesLibrarySearch("PULLUP BAR"))
    #expect(Exercise.benchPress.matchesLibrarySearch("squat rack"))
    #expect(Exercise.benchPress.matchesLibrarySearch("rack"))
    #expect(!Exercise.benchPress.matchesLibrarySearch("squat"))
    #expect(!Exercise.pushUp.matchesLibrarySearch("flat bench"))
}

@Test func previewFollowsEditsAndTimingWithoutCommittingAnything() async throws {
    // Verify the full 96-cell (gym x split x minutes) rep/rest/timing matrix in memory
    // without blocking @MainActor on 96 atomic disk writes.
    for gym in Gym.starters {
        for day in Split.allCases {
            for minutes in [20, 30, 45, 60] {
                let planner = Planner(gym: gym, split: day, minutes: minutes, preferences: [:], recovery: [:])
                let exercises = planner.exercises(variation: 1)
                let loads = Dictionary(uniqueKeysWithValues: exercises.compactMap { lift in
                    gym.range(for: lift).map { (lift, $0.minimum) }
                })
                let lifts = exercises.isEmpty ? [] : try planner.makePlan(exercises: exercises, loads: loads).lifts
                let timing = WorkoutTiming(lifts: lifts, minutes: minutes)
                let focused = exercises.last
                let routine = MovementRoutine(
                    lifts: lifts, split: day, minutes: minutes, focus: focused, unit: gym.unit
                )
                guard let routine else {
                    #expect(exercises.isEmpty)
                    continue
                }
                #expect(routine.items.map(\.id) == exercises)
                #expect(routine.items[routine.startIndex].id == focused)
                #expect(routine.minutes == minutes && routine.split == day)
                #expect(routine.workSets == timing.workSets)
                for item in routine.items {
                    let expectedReps: [Int]
                    if day == .light {
                        expectedReps = item.id.isCore ? [12, 12] : [6, 6]
                    } else if item.id.heavy {
                        expectedReps = [5, 4, 3]
                    } else {
                        expectedReps = item.id.isCore ? [20, 20, 20] : [10, 10, 10]
                    }
                    #expect(item.workReps == expectedReps)
                    #expect(item.rest == (item.id.heavy ? WorkoutTiming.heavyRest : (item.id.isCore ? WorkoutTiming.coreRest : timing.regularRest)))
                }
            }
        }
    }

    // Verify WorkoutStore integration (shuffle, focus, no committed loads/sessions) across starter gyms.
    try await MainActor.run {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = WorkoutStore(file: LocalLog(url: folder.appending(path: "workout.json")))
        for gym in store.log.gyms {
            store.choose(gym)
            for day in [Split.push, .light] {
                store.switchTo(day)
                store.setDuration(day == .light ? 20 : 45)
                store.shuffle()
                let before = store.loads
                let focused = store.exercises.last
                let routine = try #require(store.movementRoutine(focus: focused))
                #expect(routine.items.map(\.id) == store.exercises)
                #expect(routine.items[routine.startIndex].id == focused)
                #expect(routine.minutes == store.minutes && routine.split == day)
                #expect(routine.workSets == store.timing?.workSets)
                #expect(before == store.loads)
                #expect(store.log.active == nil && store.log.history.isEmpty)
            }
        }
    }
}

@MainActor @Test func previewFollowsReplacementWithDifferentEquipment() throws {
    let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = WorkoutStore(file: LocalLog(url: folder.appending(path: "workout.json")))
    store.choose(store.log.gyms[0])
    let before = try #require(store.movementRoutine())
    #expect(before.items.first?.id == .benchPress)
    store.replace(.benchPress, with: .pushUp)
    let after = try #require(store.movementRoutine(focus: .pushUp))
    #expect(after.items.first?.id == .pushUp)
    #expect(after.items.first?.workReps == [10, 10, 10])
    #expect(before.items.first?.workReps == [5, 4, 3])
    #expect(after.focusOne && !before.focusOne)
    #expect(MovementRoutine(exercise: .pullUp).items.first?.rest == nil)
}

@Test func focusedRoutineReturnsNilWhenExerciseIsAbsent() throws {
    let gym = Gym.starters[0]
    let bench = try PlannedLift.build(.benchPress, in: gym, topLoad: 135, light: false)
    let row = try PlannedLift.build(.dumbbellRow, in: gym, topLoad: 35, light: false)
    let present = try #require(MovementRoutine(lifts: [bench, row], split: .full, minutes: 30, focus: .dumbbellRow))
    #expect(present.startIndex == 1)
    #expect(present.items[present.startIndex].id == .dumbbellRow)
    #expect(MovementRoutine(lifts: [bench, row], split: .full, minutes: 30, focus: .pullUp) == nil)
    #expect(MovementRoutine(lifts: [], split: .full, minutes: 30, focus: nil) == nil)
}

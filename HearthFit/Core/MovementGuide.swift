import Foundation

/// Data embedded with the app. Each camera has one or two normalized landmark paths.
/// The exercise identifier, rather than its display name, determines the resources.
struct MovementGuide: Decodable, Identifiable {
    let id: Exercise
    let angles: [String]
    let phase: [String]
    let cues: [String]
    let tracks: [[[Point]]]
    let timing: Timing?

    /// A full recording has a path sample per video frame. A second pair of
    /// phases covers the other side, with its own landmarks and timing.
    struct Timing: Decodable {
        let frames: [Int]
        let fps: Int

        static let symmetric = Timing(frames: [60, 60], fps: 30)

        var frameCount: Int { frames.reduce(0, +) }
        var duration: Double { Double(frameCount) / Double(fps) }

        /// Keep subframe progress during seeks. Converting seconds directly to
        /// integer ticks can truncate a frame boundary (e.g. 44/30 s) by a tick.
        func tick(at seconds: Double, timescale: Int) -> Int {
            precondition(timescale.isMultiple(of: fps))
            let frame = min(Double(frameCount - 1), max(0, seconds) * Double(fps) + 0.0001)
            return Int(frame * Double(timescale / fps))
        }

        func frame(at seconds: Double) -> Int { tick(at: seconds, timescale: fps) }

        func isValid(for samples: Int) -> Bool {
            [30, 60].contains(fps) && [2, 4].contains(frames.count)
                && frames.allSatisfy { $0 >= 2 && $0 <= samples } && frameCount == samples
        }
    }

    var clock: Timing { timing ?? .symmetric }

    struct Position {
        let segment: Int
        let path: Range<Int>
        let sample: Int

        var cue: Int { segment % 2 }
        var side: Int { segment / 2 + 1 }
    }

    struct Point: Decodable {
        let x: Double
        let y: Double

        init(from decoder: Decoder) throws {
            var values = try decoder.unkeyedContainer()
            x = try values.decode(Double.self)
            y = try values.decode(Double.self)
            guard values.isAtEnd, (0...1).contains(x), (0...1).contains(y) else {
                throw DecodingError.dataCorruptedError(in: values, debugDescription: "Invalid path coordinate")
            }
        }
    }

    private static let sideFrames = 60
    private static let hold = 5

    /// The return phase plays the 55 rendered poses in reverse. Each phase
    /// starts with a five-frame hold. Clamp the last seek inside the movie.
    static func sample(at seconds: Double) -> Int {
        sample(frame: Timing.symmetric.frame(at: seconds))
    }

    private static func sample(frame: Int) -> Int {
        let pose = frame < sideFrames ? frame - hold : 2 * sideFrames - 1 - frame
        return min(sideFrames - hold - 1, max(0, pose))
    }

    func position(at seconds: Double) -> Position {
        let frame = clock.frame(at: seconds)
        guard let timing else {
            return Position(
                segment: frame >= Self.sideFrames ? 1 : 0,
                path: 0..<(Self.sideFrames - Self.hold), sample: Self.sample(frame: frame))
        }
        var start = 0
        for (segment, count) in timing.frames.enumerated() {
            if frame < start + count {
                return Position(segment: segment, path: start..<(start + count), sample: frame - start)
            }
            start += count
        }
        preconditionFailure("A validated guide covers the entire movie")
    }

    func phaseLabel(at position: Position) -> String {
        let name = phase[position.cue]
        return clock.frames.count == 4 ? "\(name) · \(position.side)/2" : name
    }

    static func catalog(from data: Data) throws -> [Exercise: MovementGuide] {
        let guides = try JSONDecoder().decode([MovementGuide].self, from: data)
        var result: [Exercise: MovementGuide] = [:]
        for guide in guides {
            guard result[guide.id] == nil,
                [guide.angles, guide.phase, guide.cues].allSatisfy({
                    $0.count == 2 && !$0.contains(where: \.isEmpty)
                }),
                guide.tracks.count == 2,
                guide.tracks.allSatisfy({ view in
                    (1...2).contains(view.count) && view.allSatisfy { path in
                        guide.timing?.isValid(for: path.count) ?? (path.count == sideFrames - hold)
                    }
                })
            else {
                throw DecodingError.dataCorrupted(
                    .init(
                        codingPath: [], debugDescription: "Malformed movement guide for \(guide.id.rawValue)"
                    ))
            }
            result[guide.id] = guide
        }
        return result
    }

    static func cover(_ exercise: Exercise) -> String { "demo-" + exercise.rawValue }
    func movie(angle: Int) -> String { Self.cover(id) + "-\(angle)" }
}

/// Snapshot of playback state handed between the inline workout player and full-screen preview.
struct MovementPlaybackState: Equatable {
    let exercise: Exercise
    var seconds: Double = 0
    var angle: Int = 0
    var halfSpeed = false
    var playing: Bool? = nil
    var autoPaused = false
    var completedLoops = 0
}

/// Plays repeating exercise demos `maxLoops` times (default 2) and then pauses cleanly,
/// while keeping manual pause distinct from auto-pause so advancing to the next lift
/// plays a fresh demo unless the lifter explicitly paused.
struct MovementPlaybackTracker: Equatable {
    static let defaultLoops = 2

    let maxLoops: Int
    private(set) var completedLoops = 0
    private(set) var manuallyPaused = false
    private(set) var autoPaused = false

    init(maxLoops: Int = Self.defaultLoops) {
        self.maxLoops = max(1, maxLoops)
    }

    var shouldAutoPlay: Bool { !manuallyPaused }

    mutating func resetForNewExercise() {
        completedLoops = 0
        autoPaused = false
    }

    mutating func userSetPlaying(_ playing: Bool) {
        manuallyPaused = !playing
        autoPaused = false
        if playing { completedLoops = 0 }
    }

    mutating func syncedFromExternal(playing: Bool?) {
        guard let playing else { return }
        manuallyPaused = !playing
        autoPaused = false
        if playing { completedLoops = 0 }
    }

    mutating func restore(from state: MovementPlaybackState) {
        completedLoops = max(0, min(maxLoops - 1, state.completedLoops))
        if state.autoPaused {
            autoPaused = true
            manuallyPaused = false
        } else if let play = state.playing {
            manuallyPaused = !play
            autoPaused = false
        }
    }

    mutating func restart() {
        completedLoops = 0
        autoPaused = false
    }

    /// Record a completed animation rep. Returns `true` to loop from 0,
    /// or `false` once `maxLoops` full plays have completed and playback should pause.
    mutating func handleClipEnded() -> Bool {
        completedLoops += 1
        if completedLoops < maxLoops {
            return true
        }
        completedLoops = 0
        autoPaused = true
        return false
    }

    func playbackState(
        exercise: Exercise,
        seconds: Double,
        angle: Int,
        halfSpeed: Bool,
        playerPlaying: Bool,
        playerFailed: Bool
    ) -> MovementPlaybackState {
        if playerFailed {
            return MovementPlaybackState(
                exercise: exercise,
                seconds: seconds,
                angle: angle,
                halfSpeed: halfSpeed,
                playing: nil,
                autoPaused: false,
                completedLoops: 0
            )
        }
        if autoPaused {
            return MovementPlaybackState(
                exercise: exercise,
                seconds: seconds,
                angle: angle,
                halfSpeed: halfSpeed,
                playing: false,
                autoPaused: true,
                completedLoops: 0
            )
        }
        if manuallyPaused {
            return MovementPlaybackState(
                exercise: exercise,
                seconds: seconds,
                angle: angle,
                halfSpeed: halfSpeed,
                playing: false,
                autoPaused: false,
                completedLoops: completedLoops
            )
        }
        return MovementPlaybackState(
            exercise: exercise,
            seconds: seconds,
            angle: angle,
            halfSpeed: halfSpeed,
            playing: playerPlaying,
            autoPaused: false,
            completedLoops: completedLoops
        )
    }
}

/// A read-only snapshot of a draft, a live plan, or one exercise from the library.
/// Only the presenting screen can offer to start an already verified draft.
struct MovementRoutine: Identifiable {
    struct Item: Identifiable {
        let id: Exercise
        let workReps: [Int]
        let rest: Int?
        var targets: [SetTarget]?
        var unit: WeightUnit?
    }

    let id = UUID()
    let items: [Item]
    let split: Split?
    let minutes: Int?
    let startIndex: Int
    let focusOne: Bool
    let restUntil: Date?

    var workSets: Int { items.reduce(0) { $0 + $1.workReps.count } }

    init(exercise: Exercise) {
        items = [Item(id: exercise, workReps: [], rest: nil)]
        split = nil
        minutes = nil
        startIndex = 0
        focusOne = true
        restUntil = nil
    }

    init?(lifts: [PlannedLift], split: Split, minutes: Int, focus: Exercise? = nil, restUntil: Date? = nil,
          unit: WeightUnit? = nil, unresolved: Set<Exercise> = []) {
        guard !lifts.isEmpty else { return nil }
        if let focus {
            guard let index = lifts.firstIndex(where: { $0.exercise == focus }) else { return nil }
            startIndex = index
        } else {
            startIndex = 0
        }
        let timing = WorkoutTiming(lifts: lifts, minutes: minutes)
        items = lifts.map { lift in
            Item(
                id: lift.exercise, workReps: lift.sets.filter { !$0.isWarmup }.map(\.reps),
                rest: lift.exercise.heavy ? WorkoutTiming.heavyRest : (lift.exercise.isCore ? WorkoutTiming.coreRest : timing.regularRest),
                targets: unresolved.contains(lift.exercise) ? nil : lift.sets, unit: unit)
        }
        self.split = split
        self.minutes = minutes
        focusOne = focus != nil || items.count == 1
        self.restUntil = restUntil
    }
}

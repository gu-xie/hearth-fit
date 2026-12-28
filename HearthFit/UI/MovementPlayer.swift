import AVFoundation
import SwiftUI

/// One silent player per open preview. A new movie or a new drag supersedes
/// outstanding seeks. Never restart playback from a stale completion.
@MainActor @Observable
final class MovementPlayer {
    let video = AVPlayer()
    private(set) var playing = false
    private(set) var halfSpeed = false
    private(set) var ready = false
    private(set) var failed = false
    private(set) var dragging = false
    private var active = true
    private var position: Double = 0
    private var clock = MovementGuide.Timing.symmetric
    private var seeking = false
    @ObservationIgnored private var request = 0
    @ObservationIgnored private var seekTask: Task<Void, Never>?

    // An end notification can arrive just after the scene becomes inactive.
    // Prepare the next rep in that case, but wait for the scene to resume to play.
    var acceptsCompletion: Bool { playing && !dragging && !seeking && ready && !failed }
    var advancing: Bool { active && acceptsCompletion }
    var seconds: Double {
        guard !seeking, ready else { return position }
        let time = video.currentTime().seconds
        return time.isFinite ? time : position
    }

    init() {
        video.isMuted = true
        video.actionAtItemEnd = .pause
        video.automaticallyWaitsToMinimizeStalling = false
        video.preventsDisplaySleepDuringVideoPlayback = false
    }

    func load(_ guide: MovementGuide?, angle: Int, at time: Double = 0) {
        clear()
        guard let guide,
            let url = Bundle.main.url(forResource: guide.movie(angle: angle), withExtension: "mp4")
        else {
            fail()
            return
        }
        clock = guide.clock
        video.replaceCurrentItem(with: AVPlayerItem(url: url))
        seek(time)
    }

    func setActive(_ value: Bool) {
        active = value
        if !active { dragging = false }
        updateRate()
    }

    func setPlaying(_ value: Bool) {
        playing = value
        if value, seconds >= clock.duration { seek(0) } else { updateRate() }
    }

    func changeSpeed() {
        setHalfSpeed(!halfSpeed)
    }

    func setHalfSpeed(_ value: Bool) {
        guard halfSpeed != value else { return }
        halfSpeed = value
        updateRate()
    }

    func scrub(to seconds: Double, finished: Bool) {
        dragging = !finished
        video.pause()
        seek(seconds)
    }

    func seek(_ value: Double) {
        guard video.currentItem != nil, !failed, value.isFinite else { return }
        let timescale = 600
        let destination = CMTime(
            value: Int64(clock.tick(at: value, timescale: timescale)), timescale: Int32(timescale))
        position = destination.seconds
        seeking = true
        request += 1
        let token = request
        seekTask?.cancel()
        seekTask = Task { [weak self, video] in
            guard !Task.isCancelled else { return }
            let finished = await video.seek(to: destination, toleranceBefore: .zero, toleranceAfter: .zero)
            guard let self, request == token, !Task.isCancelled else { return }
            seeking = false
            guard finished, video.currentItem?.status != .failed else {
                fail()
                return
            }
            ready = true
            updateRate()
        }
    }

    private func updateRate() {
        if advancing {
            video.playImmediately(atRate: halfSpeed ? 0.5 : 1)
        } else {
            video.pause()
        }
    }

    func fail() {
        clear()
        failed = true
        playing = false
    }

    func clear() {
        request += 1
        seekTask?.cancel()
        seekTask = nil
        video.pause()
        video.replaceCurrentItem(with: nil)
        position = 0
        ready = false
        failed = false
        dragging = false
        seeking = false
    }
}

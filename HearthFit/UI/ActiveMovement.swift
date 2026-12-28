import SwiftUI

/// The session chooses the lift. Playback, rest and set logging use separate
/// clocks so a paused demonstration never pauses a workout or starts a set.
struct ActiveMovement: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.scenePhase) private var scene
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var player = MovementPlayer()
    @State private var angle = 0
    @State private var visible = true
    @State private var tracker = MovementPlaybackTracker()
    let exercise: Exercise
    let covered: Bool
    @Binding var syncedPlayback: MovementPlaybackState?
    var maxStageWidth: CGFloat = 378
    var expandIdentifier: String = "previewActive"
    var onDisappearState: ((MovementPlaybackState) -> Void)? = nil
    let expand: (MovementPlaybackState) -> Void

    private var guide: MovementGuide? { MovementGuide.library[exercise] }
    private var active: Bool { scene == .active && !covered && visible }
    private var stageTint: Color { MovementStagePalette.tint(for: exercise.muscle.group) }
    private var traceTint: Color { MovementStagePalette.traceTint(for: exercise.muscle.group) }
    private var playbackState: MovementPlaybackState {
        tracker.playbackState(
            exercise: exercise,
            seconds: player.seconds,
            angle: angle,
            halfSpeed: player.halfSpeed,
            playerPlaying: player.playing,
            playerFailed: player.failed
        )
    }

    var body: some View {
        let clock = guide?.clock ?? .symmetric
        TimelineView(.animation(minimumInterval: 1 / Double(clock.fps), paused: !player.advancing)) { _ in
            let time = player.seconds
            let position = guide?.position(at: time)
            let progress = min(1, max(0, time / clock.duration))
            VStack(alignment: .leading, spacing: 8) {
                MovementFilm(exercise: exercise, player: player, angle: angle, path: true, time: time, blend: .inline)
                    .overlay(alignment: .topLeading) {
                        if let guide, let position, !player.failed {
                            IndexLabel(guide.phaseLabel(at: position), tint: stageTint)
                                .padding(.vertical, 5)
                                .padding(.horizontal, 10)
                                .background(MovementStagePalette.darkGlassFill, in: Capsule())
                                .overlay {
                                    Capsule().stroke(MovementStagePalette.darkGlassStroke, lineWidth: 0.75)
                                }
                                .padding(10)
                                .dynamicTypeSize(...DynamicTypeSize.xLarge)
                                .accessibilityHidden(true)
                        }
                    }
                    .overlay(alignment: .topTrailing) {
                        control("arrow.up.left.and.arrow.down.right", "Expand \(exercise.title)", expandIdentifier) {
                            expand(playbackState)
                        }.padding(4)
                    }
                    .overlay(alignment: .bottom) { transport }
                    .overlay(alignment: .bottom) {
                        GeometryReader { geo in
                            ZStack(alignment: .leading) {
                                Capsule().fill(MovementStagePalette.progressTrack)
                                Capsule().fill(traceTint)
                                    .frame(width: max(0, geo.size.width * progress))
                            }
                        }
                        .frame(height: 2.5)
                        .padding(.horizontal, 14)
                        .padding(.bottom, 5)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                    }
                    .stageViewportFrame(colorScheme: colorScheme)
                    .frame(maxWidth: maxStageWidth)
                    .frame(maxWidth: .infinity)
                    .onGeometryChange(for: Bool.self) { geo in
                        guard let bounds = geo.bounds(of: .scrollView) else { return true }
                        return bounds.intersects(CGRect(origin: .zero, size: geo.size))
                    } action: { visible = $0 }
                if let guide {
                    // Reserve both line heights so the next set never moves under a finger.
                    ZStack(alignment: .topLeading) {
                        ForEach(0..<2, id: \.self) { index in
                            Text(guide.cues[index])
                                .opacity(index == position?.cue ? 1 : 0)
                                // The stable label below speaks both cues once, even
                                // when the visible phase changes under VoiceOver.
                                .accessibilityHidden(true)
                        }
                    }
                    .font(.subheadline.weight(.medium))
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(guide.cues.joined(separator: " "))
                    .accessibilityAddTraits(.isStaticText)
                    .accessibilityIdentifier("inlineGuide.\(exercise.rawValue)")
                }
            }
        }
        .onAppear {
            if let restored = syncedPlayback, restored.exercise == exercise {
                syncedPlayback = nil
                let nextAngle = restored.angle == 1 ? 1 : 0
                angle = nextAngle
                player.setHalfSpeed(restored.halfSpeed)
                tracker.restore(from: restored)
                player.setActive(active)
                if restored.autoPaused {
                    player.setPlaying(false)
                } else if let play = restored.playing {
                    player.setPlaying(play && !reduced)
                } else {
                    player.setPlaying(tracker.shouldAutoPlay && !reduced)
                }
                player.load(guide, angle: nextAngle, at: restored.seconds)
            } else {
                tracker.resetForNewExercise()
                player.setActive(active)
                player.setPlaying(tracker.shouldAutoPlay && !reduced)
                player.load(guide, angle: angle)
            }
        }
        .onChange(of: exercise) {
            angle = 0
            syncedPlayback = nil
            tracker.resetForNewExercise()
            player.setPlaying(tracker.shouldAutoPlay && !reduced)
            player.load(guide, angle: 0)
        }
        .onChange(of: syncedPlayback) { _, updated in
            guard let updated else { return }
            syncedPlayback = nil
            guard updated.exercise == exercise else { return }
            let nextAngle = updated.angle == 1 ? 1 : 0
            let needsReload = angle != nextAngle || clock.frame(at: player.seconds) != clock.frame(at: updated.seconds)
            angle = nextAngle
            player.setHalfSpeed(updated.halfSpeed)
            tracker.restore(from: updated)
            if updated.autoPaused {
                player.setPlaying(false)
            } else if let play = updated.playing {
                player.setPlaying(play)
            }
            if needsReload {
                player.load(guide, angle: nextAngle, at: updated.seconds)
            }
        }
        .onChange(of: active) { player.setActive(active) }
        .onChange(of: reduced) {
            if reduced {
                tracker.userSetPlaying(false)
                player.setPlaying(false)
            }
        }
        .onMovementEnd(player) {
            if tracker.handleClipEnded() {
                player.seek(0)
            } else {
                player.setPlaying(false)
                player.seek(0)
            }
        }
        .onDisappear {
            if !player.failed {
                onDisappearState?(playbackState)
            }
            player.clear()
        }
    }

    @ViewBuilder private var transport: some View {
        if let guide, !player.failed {
            HStack(spacing: 2) {
                control(player.playing ? "pause.fill" : "play.fill", player.playing ? "Pause demo" : "Play demo",
                        "inlinePlay") {
                    let next = !player.playing
                    tracker.userSetPlaying(next)
                    player.setPlaying(next)
                }
                Spacer()
                Button { player.changeSpeed() } label: {
                    Text(player.halfSpeed ? "½×" : "1×")
                        .font(.system(size: 15, weight: .semibold, design: .rounded))
                        .foregroundStyle(player.halfSpeed ? stageTint : .white)
                        .frame(width: 36, height: 36)
                        .background(MovementStagePalette.darkGlassFill, in: Circle())
                        .overlay {
                            Circle().stroke(
                                player.halfSpeed ? stageTint.opacity(0.65) : MovementStagePalette.darkGlassStroke,
                                lineWidth: 0.75
                            )
                        }
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("Demo speed")
                .accessibilityValue(player.halfSpeed ? "Half speed" : "Normal speed")
                .accessibilityIdentifier("inlineSpeed")
                control("rotate.3d", "Change demo angle", "inlineAngle") {
                    let time = player.seconds
                    angle = 1 - angle
                    player.load(guide, angle: angle, at: time)
                }.accessibilityValue(guide.angles[angle])
            }
            .padding(.horizontal, 4)
            .padding(.bottom, 8)
        }
    }

    private func control(_ icon: String, _ title: String, _ id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 36, height: 36)
                .background(MovementStagePalette.darkGlassFill, in: Circle())
                .overlay {
                    Circle().stroke(MovementStagePalette.darkGlassStroke, lineWidth: 0.75)
                }
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityLabel(title)
        .accessibilityIdentifier(id)
    }
}

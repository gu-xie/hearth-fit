import AVFoundation
import Combine
import SwiftUI

struct MovementThumbnail: View {
    let exercise: Exercise

    var body: some View {
        Group {
            if let image = UIImage(named: MovementGuide.cover(exercise) + ".jpg") {
                Image(uiImage: image).resizable().scaledToFit()
            } else {
                Brand.raised.aspectRatio(1.2, contentMode: .fit)
                    .overlay(Image(systemName: "figure.strengthtraining.traditional"))
            }
        }
        .accessibilityHidden(true)
    }
}

/// A separate hit target lets someone inspect an exercise without choosing it.
struct WatchExerciseButton: View {
    let exercise: Exercise
    var compact = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            if compact {
                Image(systemName: "play.circle.fill").font(.title2)
                    .foregroundStyle(Brand.accent)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            } else {
                MovementThumbnail(exercise: exercise)
                    .frame(width: 52, height: 44)
                    .overlay(alignment: .bottomTrailing) {
                        Image(systemName: "play.circle.fill")
                            .font(.system(size: 14, weight: .semibold))
                            .symbolRenderingMode(.palette)
                            .foregroundStyle(.black, .white)
                            .padding(2)
                    }
                    .clipShape(Plate(cut: 5))
                    .contentShape(Rectangle())
            }
        }
        .buttonStyle(.borderless)
        .accessibilityLabel("Preview " + exercise.title)
        .accessibilityIdentifier("watch.\(exercise.rawValue)")
    }
}

final class VideoSurface: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var display: AVPlayerLayer { layer as! AVPlayerLayer }
}

struct ClipDisplay: UIViewRepresentable {
    let player: AVPlayer
    func makeUIView(context: Context) -> VideoSurface {
        let view = VideoSurface()
        view.display.videoGravity = .resizeAspect
        view.display.player = player
        view.backgroundColor = .clear
        view.isUserInteractionEnabled = false
        return view
    }
    func updateUIView(_ view: VideoSurface, context: Context) {
        if view.display.player !== player { view.display.player = player }
    }
    static func dismantleUIView(_ view: VideoSurface, coordinator: ()) {
        view.display.player = nil
    }
}

struct MotionPath: View {
    let tracks: [[MovementGuide.Point]]
    let seconds: Double
    let tint: Color

    var body: some View {
        Canvas { context, size in
            let sample = MovementGuide.sample(at: seconds)
            for path in tracks where path.count > sample {
                let points = path.map { CGPoint(x: $0.x * size.width, y: $0.y * size.height) }
                var all = Path()
                all.addLines(points)
                context.stroke(
                    all, with: .color(.black.opacity(0.38)), style: StrokeStyle(lineWidth: 2.8, lineCap: .round))
                context.stroke(
                    all, with: .color(.white.opacity(0.82)),
                    style: StrokeStyle(lineWidth: 1.5, lineCap: .round, dash: [2, 4]))
                var trace = Path()
                trace.addLines(Array(points.prefix(sample + 1)))
                context.stroke(trace, with: .color(tint), style: StrokeStyle(lineWidth: 2.1, lineCap: .round))
                func dot(_ p: CGPoint, _ radius: CGFloat, _ color: Color) {
                    let frame = CGRect(x: p.x - radius, y: p.y - radius, width: radius * 2, height: radius * 2)
                    context.fill(Path(ellipseIn: frame), with: .color(color))
                }
                for p in [points[0], points[points.count - 1]] {
                    dot(p, 3, .black.opacity(0.64))
                    dot(p, 1.8, tint)
                }
                dot(points[sample], 6.2, .black.opacity(0.54))
                dot(points[sample], 4.4, tint)
                dot(points[sample], 2.1, .white)
            }
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
}

/// Fit the video and its projected path to exactly the same bounds at every size.
struct MovementFilm: View {
    let exercise: Exercise
    let player: MovementPlayer
    let angle: Int
    let path: Bool
    let time: Double

    var body: some View {
        let guide = MovementGuide.library[exercise]
        ZStack {
            Color(red: 0.025, green: 0.052, blue: 0.10)
            if !player.ready {
                MovementThumbnail(exercise: exercise)
            }
            ClipDisplay(player: player.video).opacity(player.ready ? 1 : 0)
                .accessibilityHidden(true)
            if path, player.ready, let guide {
                MotionPath(tracks: guide.tracks[angle], seconds: time, tint: Brand.color(for: exercise.muscle.group))
            }
            if player.failed {
                Text("This demo is unavailable.")
                    .foregroundStyle(.white)
                    .padding(9)
                    .background(.black.opacity(0.84), in: Plate(cut: 4))
            }
        }
        .aspectRatio(1.2, contentMode: .fit)
    }
}

extension View {
    func onMovementEnd(_ player: MovementPlayer, finished: @escaping () -> Void) -> some View {
        self
        .onReceive(
            NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification)
                .receive(on: RunLoop.main)
        ) { note in
            guard let ended = note.object as? AVPlayerItem, ended === player.video.currentItem,
                player.acceptsCompletion
            else { return }
            finished()
        }
        .onReceive(
            NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification)
                .receive(on: RunLoop.main)
        ) { note in
            if let failed = note.object as? AVPlayerItem, failed === player.video.currentItem { player.fail() }
        }
    }
}

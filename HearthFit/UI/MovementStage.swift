import AVFoundation
import Combine
import SwiftUI

enum StageBlend {
    case inline
    case preview
}

/// Color tokens for the dark 3D movement studio and its floating glass controls.
/// These stay luminous in both Light and Dark appearances so overlay text and
/// motion paths always maintain high contrast over the rendered studio slate.
enum MovementStagePalette {
    static let lightStudioSlate = Color(red: 0.055, green: 0.088, blue: 0.145)
    static let darkGlassFill = Color(red: 0.07, green: 0.11, blue: 0.18).opacity(0.76)
    static let darkGlassStroke = Color.white.opacity(0.16)
    static let shadowColor = Color(red: 0.04, green: 0.07, blue: 0.12).opacity(0.14)

    static func edgeColor(for colorScheme: ColorScheme) -> Color {
        colorScheme == .dark ? Brand.canvas : lightStudioSlate
    }

    static func tint(for group: TrainingGroup) -> Color {
        switch group {
        case .push: Color(red: 0x69 / 255.0, green: 0xCE / 255.0, blue: 0xFF / 255.0)
        case .pull: Color(red: 0xBC / 255.0, green: 0xA6 / 255.0, blue: 0xFF / 255.0)
        case .legs: Color(red: 0xFF / 255.0, green: 0xB4 / 255.0, blue: 0x7E / 255.0)
        }
    }
}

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

/// Subtle 4-sided atmospheric feathering that melts rendered studio edges into
/// either the Dark Mode canvas or the Light Mode deep slate studio viewport.
struct StageEdgeFeather: View {
    let edge: Color
    var intensity: Double = 1.0

    var body: some View {
        GeometryReader { geo in
            let maxSide = max(geo.size.width, geo.size.height)
            ZStack {
                // Bottom floor dissolve — melts the lit studio floor smoothly away.
                LinearGradient(
                    stops: [
                        .init(color: .clear, location: 0.0),
                        .init(color: .clear, location: 0.68),
                        .init(color: edge.opacity(0.45 * intensity), location: 0.82),
                        .init(color: edge.opacity(0.92 * intensity), location: 0.94),
                        .init(color: edge.opacity(intensity), location: 1.0),
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
                // Top edge dissolve.
                LinearGradient(
                    stops: [
                        .init(color: edge.opacity(intensity), location: 0.0),
                        .init(color: edge.opacity(0.55 * intensity), location: 0.06),
                        .init(color: .clear, location: 0.16),
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
                // Leading edge dissolve.
                LinearGradient(
                    stops: [
                        .init(color: edge.opacity(intensity), location: 0.0),
                        .init(color: edge.opacity(0.52 * intensity), location: 0.05),
                        .init(color: .clear, location: 0.14),
                    ],
                    startPoint: .leading,
                    endPoint: .trailing
                )
                // Trailing edge dissolve.
                LinearGradient(
                    stops: [
                        .init(color: .clear, location: 0.86),
                        .init(color: edge.opacity(0.52 * intensity), location: 0.95),
                        .init(color: edge.opacity(intensity), location: 1.0),
                    ],
                    startPoint: .leading,
                    endPoint: .trailing
                )
                // Gentle corner vignette that preserves full clarity on the athlete.
                RadialGradient(
                    stops: [
                        .init(color: .clear, location: 0.48),
                        .init(color: edge.opacity(0.45 * intensity), location: 1.0),
                    ],
                    center: .center,
                    startRadius: maxSide * 0.24,
                    endRadius: maxSide * 0.72
                )
            }
        }
        .allowsHitTesting(false)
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
                ZStack {
                    MovementStagePalette.lightStudioSlate
                    MovementThumbnail(exercise: exercise)
                    StageEdgeFeather(edge: MovementStagePalette.lightStudioSlate, intensity: 0.85)
                }
                .frame(width: 52, height: 44)
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "play.circle.fill")
                        .font(.system(size: 14, weight: .semibold))
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(MovementStagePalette.lightStudioSlate, .white)
                        .padding(2)
                }
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(Brand.separator.opacity(0.5), lineWidth: 0.75)
                }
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

/// Fit the video, its atmospheric edge feathering, and its projected path to
/// exactly the same 1.2 aspect bounds at every size.
struct MovementFilm: View {
    @Environment(\.colorScheme) private var colorScheme
    let exercise: Exercise
    let player: MovementPlayer
    let angle: Int
    let path: Bool
    let time: Double
    var blend: StageBlend = .inline

    var body: some View {
        let guide = MovementGuide.library[exercise]
        let edge = MovementStagePalette.edgeColor(for: colorScheme)
        let stageTint = MovementStagePalette.tint(for: exercise.muscle.group)
        let glowOpacity = colorScheme == .dark ? 0.10 : 0.12

        ZStack {
            edge
            GeometryReader { geo in
                RadialGradient(
                    colors: [stageTint.opacity(glowOpacity), .clear],
                    center: .center,
                    startRadius: 12,
                    endRadius: max(geo.size.width, geo.size.height) * (blend == .preview ? 0.62 : 0.56)
                )
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)

            if !player.ready {
                MovementThumbnail(exercise: exercise)
            }
            ClipDisplay(player: player.video)
                .opacity(player.ready ? 1 : 0)
                .accessibilityHidden(true)

            // Feather edges before drawing MotionPath so path tracking stays razor-sharp.
            StageEdgeFeather(edge: edge)

            if path, player.ready, let guide {
                MotionPath(tracks: guide.tracks[angle], seconds: time, tint: stageTint)
            }
            if player.failed {
                Text("This demo is unavailable.")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(MovementStagePalette.darkGlassFill, in: Capsule())
                    .overlay {
                        Capsule().stroke(MovementStagePalette.darkGlassStroke, lineWidth: 0.75)
                    }
            }
        }
        .aspectRatio(1.2, contentMode: .fit)
    }
}

extension View {
    /// Dark Mode leaves the stage borderless so it melts directly into Brand.canvas;
    /// Light Mode frames the dark studio slate inside a clean rounded instrument window.
    @ViewBuilder
    func stageViewportFrame(colorScheme: ColorScheme, cornerRadius: CGFloat = 16) -> some View {
        if colorScheme == .dark {
            self
        } else {
            let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
            self
                .clipShape(shape)
                .background {
                    shape.fill(MovementStagePalette.lightStudioSlate)
                        .shadow(color: MovementStagePalette.shadowColor, radius: 10, x: 0, y: 4)
                        .allowsHitTesting(false)
                }
                .overlay {
                    shape.stroke(Brand.separator.opacity(0.9), lineWidth: 1)
                        .allowsHitTesting(false)
                }
        }
    }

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

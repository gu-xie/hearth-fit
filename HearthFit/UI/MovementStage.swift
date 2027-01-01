import AVFoundation
import Combine
import SwiftUI

enum StageBlend {
    case inline
    case preview
}

/// The exercise demo follows the resolved app appearance via Brand semantic tokens.
enum MovementStagePalette {
    static var studioBackdrop: Color {
        #if DEBUG
        let environment = ProcessInfo.processInfo.environment
        if let key = environment["HEARTH_UI_TEST_STORE"], UUID(uuidString: key) != nil,
           environment["HEARTH_TEST_STUDIO"] == "teal" {
            return Color(red: 0x82 / 255.0, green: 0xB6 / 255.0, blue: 0xB1 / 255.0)
        }
        #endif
        return Brand.raised
    }
    static var darkGlassFill: Color { Brand.surface }
    static var darkGlassStroke: Color { Brand.separator }
    static var progressTrack: Color { Brand.surface }
    static let thumbnailShadow = Color.black.opacity(0.10)

    static func shadowColor(for colorScheme: ColorScheme) -> Color {
        colorScheme == .dark
            ? Color.black.opacity(0.32)
            : Color(red: 0.04, green: 0.07, blue: 0.12).opacity(0.10)
    }

    static func tint(for group: TrainingGroup) -> Color {
        Brand.color(for: group)
    }

    static func traceTint(for group: TrainingGroup) -> Color {
        Brand.color(for: group)
    }
}

struct MovementThumbnail: View {
    let exercise: Exercise

    var body: some View {
        Group {
            if let image = UIImage(named: MovementGuide.cover(exercise) + ".png") {
                Image(uiImage: image).resizable().scaledToFit()
                    .background(MovementStagePalette.studioBackdrop)
            } else {
                MovementStagePalette.studioBackdrop.aspectRatio(1.2, contentMode: .fit)
                    .overlay(
                        Image(systemName: "figure.strengthtraining.traditional")
                            .foregroundStyle(Brand.secondary)
                    )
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
                let shape = RoundedRectangle(cornerRadius: 8, style: .continuous)
                ZStack {
                    MovementStagePalette.studioBackdrop
                    MovementThumbnail(exercise: exercise)
                }
                .frame(width: 52, height: 44)
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "play.circle.fill")
                        .font(.system(size: 14, weight: .semibold))
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(Brand.text, MovementStagePalette.darkGlassFill)
                        .padding(2)
                }
                .clipShape(shape)
                .background {
                    shape.fill(MovementStagePalette.studioBackdrop)
                        .shadow(color: MovementStagePalette.thumbnailShadow, radius: 2, x: 0, y: 1)
                        .allowsHitTesting(false)
                }
                .overlay {
                    shape.stroke(Brand.separator.opacity(0.85), lineWidth: 0.75)
                        .allowsHitTesting(false)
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
        // Keep both layers transparent so the SwiftUI backdrop shows through the movie.
        view.isOpaque = false
        view.backgroundColor = .clear
        view.display.isOpaque = false
        view.display.backgroundColor = UIColor.clear.cgColor
        view.display.videoGravity = .resizeAspect
        view.display.player = player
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
    @Environment(\.colorScheme) private var colorScheme
    let tracks: [[MovementGuide.Point]]
    let position: MovementGuide.Position
    let tint: Color

    var body: some View {
        let tokens = ThemePalette.tokens(for: colorScheme)
        let haloColor = tokens.surface.swiftUIColor
        let dashedColor = tokens.secondary.swiftUIColor

        Canvas { context, size in
            let sample = position.sample
            for path in tracks {
                // Only draw this stroke. Joining two sides would trace a
                // line across the body at the instant the working limb changes.
                let points = path[position.path].map { CGPoint(x: $0.x * size.width, y: $0.y * size.height) }
                var all = Path()
                all.addLines(points)
                context.stroke(
                    all,
                    with: .color(haloColor),
                    style: StrokeStyle(lineWidth: 3.0, lineCap: .round, lineJoin: .round)
                )
                context.stroke(
                    all,
                    with: .color(dashedColor),
                    style: StrokeStyle(lineWidth: 1.6, lineCap: .round, lineJoin: .round, dash: [3, 5])
                )
                var trace = Path()
                let returning = position.cue == 1 && position.path.lowerBound > 0
                trace.addLines(Array(returning ? points[sample...] : points[...sample]))
                context.stroke(
                    trace,
                    with: .color(haloColor),
                    style: StrokeStyle(lineWidth: 4.0, lineCap: .round, lineJoin: .round)
                )
                context.stroke(
                    trace,
                    with: .color(tint),
                    style: StrokeStyle(lineWidth: 2.3, lineCap: .round, lineJoin: .round)
                )
                func dot(_ p: CGPoint, _ radius: CGFloat, _ color: Color) {
                    let frame = CGRect(x: p.x - radius, y: p.y - radius, width: radius * 2, height: radius * 2)
                    context.fill(Path(ellipseIn: frame), with: .color(color))
                }
                for p in [points[0], points[points.count - 1]] {
                    dot(p, 3.4, haloColor)
                    dot(p, 2.2, tint)
                }
                dot(points[sample], 6.6, .black.opacity(0.22))
                dot(points[sample], 5.6, haloColor)
                dot(points[sample], 4.2, tint)
                dot(points[sample], 1.8, haloColor)
            }
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
}

/// Fit the video and its projected path to exactly the same 1.2 aspect bounds at every size.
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
        let tokens = ThemePalette.tokens(for: colorScheme)
        let traceTint = tokens.trainingGroupColor(rawValue: exercise.muscle.group.rawValue).swiftUIColor

        ZStack {
            MovementStagePalette.studioBackdrop

            if !player.ready {
                MovementThumbnail(exercise: exercise)
            }
            ClipDisplay(player: player.video)
                .opacity(player.ready ? 1 : 0)
                .accessibilityHidden(true)

            if path, player.ready, let guide {
                MotionPath(tracks: guide.tracks[angle], position: guide.position(at: time), tint: traceTint)
            }
            if player.failed {
                Text("This demo is unavailable.")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(Brand.text)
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
    /// Adapts the stage backdrop, border, and shadow to the app's resolved appearance.
    func stageViewportFrame(colorScheme: ColorScheme, cornerRadius: CGFloat = 16) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        return self
            .clipShape(shape)
            .background {
                shape.fill(MovementStagePalette.studioBackdrop)
                    .shadow(
                        color: MovementStagePalette.shadowColor(for: colorScheme),
                        radius: colorScheme == .dark ? 12 : 10,
                        x: 0,
                        y: 4
                    )
                    .allowsHitTesting(false)
            }
            .overlay {
                shape.stroke(Brand.separator.opacity(colorScheme == .dark ? 0.75 : 0.9), lineWidth: 0.75)
                    .allowsHitTesting(false)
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

import SwiftUI
import UIKit

/// Use the same scale for the anatomy, the legend, and the list. Missing data
/// stays on the uncolored model, separate from an actual estimate of zero.
private enum RecoveryPalette {
    private static let stops: [SIMD3<Double>] = [
        .init(255, 135, 77), .init(249, 125, 119), .init(178, 133, 249),
        .init(91, 161, 255), .init(73, 218, 255)
    ]

    static func tint(_ level: Int) -> Color {
        let t = Double(min(100, max(0, level))) * Double(stops.count - 1) / 100
        let index = min(Int(t), stops.count - 2)
        let rgb = (stops[index] + (stops[index + 1] - stops[index]) * (t - Double(index))) / 255
        return Color(red: rgb.x, green: rgb.y, blue: rgb.z)
    }

    static var gradient: LinearGradient {
        LinearGradient(
            colors: stride(from: 0, through: 100, by: 25).map(tint),
            startPoint: .leading, endPoint: .trailing)
    }
}

struct RecoveryMeter: View {
    let level: Int

    var body: some View {
        GeometryReader { bounds in
            Capsule().fill(Brand.separator)
                .overlay(alignment: .leading) {
                    Capsule().fill(RecoveryPalette.tint(level))
                        .frame(width: bounds.size.width * CGFloat(level) / 100)
                }
        }
        .frame(height: 5)
        .accessibilityHidden(true)
    }
}

@MainActor
extension RecoveryAtlas {
    fileprivate func image(_ muscle: Muscle? = nil) -> CGImage? {
        UIImage(named: filename(muscle))?.cgImage
    }

    private static var maps: [Self: MuscleHitMap] = [:]

    fileprivate var hitMap: MuscleHitMap {
        if let map = Self.maps[self] { return map }
        let map = MuscleHitMap(side: side) { image($0) }
        Self.maps[self] = map
        return map
    }
}

private struct Anatomy: View {
    let atlas: RecoveryAtlas
    let levels: [Muscle: Int]
    var focus: Muscle?
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        ZStack {
            if let base = atlas.image() {
                Image(decorative: base, scale: 3).resizable()
                    .colorMultiply(Color(white: focus == nil ? (scheme == .dark ? 0.88 : 1) : 0.68))
            }
            ForEach(atlas.side.groups) { muscle in
                if focus == muscle || (focus == nil && levels[muscle] != nil),
                    let layer = atlas.image(muscle)
                {
                    Image(decorative: layer, scale: 3).resizable()
                        .colorMultiply(levels[muscle].map(RecoveryPalette.tint) ?? .white)
                }
            }
        }
        .aspectRatio(0.5, contentMode: .fit)
        .accessibilityHidden(true)
    }
}

/// A close-up uses the exact same anatomy and lighting as the full map.
struct MusclePortrait: View {
    @Environment(WorkoutStore.self) private var store
    let muscle: Muscle
    let level: Int?

    private var crop: (side: RecoverySide, x: CGFloat, y: CGFloat, width: CGFloat) {
        // Arm positions move with the shoulder sockets on each model.
        let inset: CGFloat =
            switch store.log.strengthProfile?.sex {
            case .male: 0
            case nil: 0.016
            case .female: 0.032
            }
        return switch muscle {
        case .chest: (.front, 0.50, 0.232, 0.54)
        case .shoulders: (.front, 0.28 + inset, 0.217, 0.35)
        case .triceps: (.back, 0.25 + inset, 0.290, 0.33)
        case .back: (.back, 0.50, 0.271, 0.62)
        case .biceps: (.front, 0.24 + inset, 0.295, 0.34)
        case .core: (.front, 0.50, 0.363, 0.40)
        case .quads: (.front, 0.50, 0.572, 0.52)
        case .glutes: (.back, 0.50, 0.475, 0.46)
        case .hamstrings: (.back, 0.50, 0.580, 0.52)
        case .calves: (.back, 0.50, 0.798, 0.49)
        }
    }

    var body: some View {
        GeometryReader { bounds in
            let crop = self.crop
            let length = bounds.size.width / crop.width
            let atlas = RecoveryAtlas(side: crop.side, sex: store.log.strengthProfile?.sex)
            Anatomy(atlas: atlas, levels: level.map { [muscle: $0] } ?? [:], focus: muscle)
                .frame(width: length, height: length * 2)
                .position(
                    x: bounds.size.width / 2 + length * (0.5 - crop.x),
                    y: bounds.size.height / 2 + length * 2 * (0.5 - crop.y))
        }
        .aspectRatio(1, contentMode: .fit)
        .background(Brand.raised)
        .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
        .accessibilityHidden(true)
    }
}

private struct RecoveryFigure: View {
    @Environment(WorkoutStore.self) private var store
    let side: RecoverySide
    let levels: [Muscle: Int]
    var enlarged = false
    let select: (Muscle) -> Void
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let atlas = RecoveryAtlas(side: side, sex: store.log.strengthProfile?.sex)
        Color.clear.aspectRatio(0.5, contentMode: .fit)
            .overlay {
                GeometryReader { bounds in
                    let size = bounds.size
                    Ellipse()
                        .fill(.black.opacity(scheme == .dark ? 0.43 : 0.18))
                        .frame(width: size.width * 0.63, height: size.height * 0.019)
                        .blur(radius: size.height * 0.011)
                        .position(x: size.width / 2, y: size.height * 0.98)
                    Anatomy(atlas: atlas, levels: levels)
                        .contentShape(Rectangle())
                        .onTapGesture { point in
                            if let muscle = atlas.hitMap.muscle(at: point, in: size) {
                                select(muscle)
                            }
                        }
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(enlarged ? "Enlarged \(side.rawValue) muscle map" : "\(side.title) muscle map")
            .accessibilityHint("Choose a muscle to see its recovery and history.")
            .accessibilityIdentifier(enlarged ? "enlargedRecoveryMap.\(side.rawValue)" : "recoveryMap.\(side.rawValue)")
            .accessibilityAddTraits(.isImage)
            .accessibilityActions {
                ForEach(side.groups) { muscle in
                    let estimate = levels[muscle].map { "\($0)%" } ?? "No estimate"
                    Button("\(muscle.rawValue), \(estimate)") { select(muscle) }
                }
            }
    }
}

private struct RecoveryKey: View {
    let empty: Bool
    @Environment(\.dynamicTypeSize) private var type

    var body: some View {
        if empty {
            Text("Log a work set to start.")
                .font(.footnote).foregroundStyle(Brand.text)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
        } else {
            let layout =
                type.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
                : AnyLayout(HStackLayout(spacing: 18))
            layout {
                HStack(spacing: 8) {
                    Text("0%")
                    Capsule().fill(RecoveryPalette.gradient).frame(height: 5)
                    Text("100%")
                }.monospacedDigit().environment(\.layoutDirection, .leftToRight)
                HStack(spacing: 6) {
                    Circle().fill(Brand.control).frame(width: 8, height: 8)
                    Text("No estimate").fixedSize(horizontal: false, vertical: true)
                }
            }
            .font(.caption.weight(.medium))
            .foregroundStyle(Brand.secondary)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Recovery estimates range from zero to 100 percent. Gray means no estimate.")
        }
    }
}

private struct AnatomyBackdrop: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let dark = scheme == .dark
        ZStack {
            Brand.surface
            EllipticalGradient(
                colors: [Brand.accent.opacity(dark ? 0.105 : 0.09), .clear],
                center: .init(x: 0.5, y: 0.42), startRadiusFraction: 0.05, endRadiusFraction: 0.7
            )
        }
    }
}

struct RecoveryMap: View {
    @Environment(\.dynamicTypeSize) private var type
    let levels: [Muscle: Int]
    let select: (Muscle) -> Void
    let expand: () -> Void

    var body: some View {
        VStack(spacing: 6) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    SectionHeading("Estimated recovery")
                    if !type.isAccessibilitySize {
                        Text("Tap a muscle for details")
                            .foregroundStyle(Brand.secondary).font(.caption)
                            .accessibilityHidden(true)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Button(action: expand) {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.subheadline.weight(.semibold))
                        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                        .foregroundStyle(Brand.accent)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityIdentifier("expandRecoveryMap")
                .accessibilityLabel("Enlarge muscle map")
            }
            .padding(.leading, 15).padding(.trailing, 3)
            Color.clear.aspectRatio(1.23, contentMode: .fit)
                .frame(maxWidth: 500)
                .overlay {
                    HStack(spacing: 0) {
                        ForEach(RecoverySide.allCases, id: \.self) { side in
                            RecoveryFigure(side: side, levels: levels, select: select)
                                .frame(maxWidth: .infinity)
                        }
                    }
                }
            HStack(spacing: 0) {
                ForEach(RecoverySide.allCases, id: \.self) { side in
                    IndexLabel(side.title).frame(maxWidth: .infinity).accessibilityHidden(true)
                }
            }.frame(maxWidth: 500)
            RecoveryKey(empty: levels.isEmpty)
                .padding(.horizontal, 15).padding(.top, 7).padding(.bottom, 14)
        }
        .padding(.top, 7)
        .background { AnatomyBackdrop().clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous)) }
    }
}

struct EnlargedRecoveryMap: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var side: RecoverySide = .front
    @State private var selected: Muscle?

    var body: some View {
        NavigationStack {
            TimelineView(.periodic(from: .now, by: 60)) { clock in
                let levels = store.log.recovery(at: max(clock.date, .now), including: store.recoveryActivities)
                VStack(spacing: 12) {
                    Picker("View", selection: $side) {
                        ForEach(RecoverySide.allCases, id: \.self) { side in
                            Text(side.title).tag(side)
                        }
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("recoveryView")
                    ViewThatFits(in: .vertical) {
                        content(levels)
                        ScrollView { content(levels) }
                    }
                }
                .padding(.horizontal, 18)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
                .background { AnatomyBackdrop().ignoresSafeArea() }
            }
            .navigationTitle("Estimated recovery")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
            .sheet(item: $selected) { MuscleHistory(muscle: $0) }
        }
    }

    private func content(_ levels: [Muscle: Int]) -> some View {
        VStack(spacing: 12) {
            // Fit a full figure above the key. Let short and landscape screens
            // scroll instead of shrinking it to the size of the overview.
            RecoveryFigure(side: side, levels: levels, enlarged: true) { selected = $0 }
                .frame(maxWidth: 360, minHeight: 450, idealHeight: 450, maxHeight: 720)
            Text("Tap a muscle to see its history.")
                .foregroundStyle(Brand.secondary).font(.footnote)
                .fixedSize(horizontal: false, vertical: true)
            RecoveryKey(empty: levels.isEmpty)
        }
        .padding(.bottom, 16)
        .frame(maxWidth: .infinity)
    }
}

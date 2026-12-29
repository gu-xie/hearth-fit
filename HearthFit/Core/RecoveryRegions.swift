import Foundation

#if canImport(CoreGraphics)
    import CoreGraphics
#endif

enum RecoveryOrder: String, CaseIterable {
    case group = "By group"
    case lowest = "Lowest first"
    case recent = "Most recent"

    func sorted(levels: [Muscle: Int], latest: [Muscle: Date]) -> [Muscle] {
        switch self {
        case .group: Muscle.allCases
        case .lowest: Muscle.allCases.sorted { (levels[$0] ?? 101) < (levels[$1] ?? 101) }
        case .recent: Muscle.allCases.sorted { (latest[$0] ?? .distantPast) > (latest[$1] ?? .distantPast) }
        }
    }
}

enum RecoverySide: String, CaseIterable, Sendable {
    case front, back

    var title: String { self == .front ? "Front" : "Back" }

    var groups: [Muscle] {
        switch self {
        case .front: [.chest, .shoulders, .biceps, .core, .quads]
        case .back: [.back, .shoulders, .triceps, .glutes, .hamstrings, .calves]
        }
    }
}

/// A single projection supplies both the visible pixels and the touch regions.
/// Choosing Skip in the strength profile always uses the neutral illustration.
struct RecoveryAtlas: Hashable, Sendable {
    let side: RecoverySide
    let sex: StrengthProfile.Sex?

    func filename(_ muscle: Muscle? = nil) -> String {
        let model = sex?.rawValue.lowercased() ?? "neutral"
        return "recovery-\(model)-\(side.rawValue)" + (muscle.map { "-\($0.rawValue)" } ?? "") + ".png"
    }
}

#if canImport(CoreGraphics)
    /// Sample the very same alpha masks as the displayed layers, including both
    /// limbs. Only build the small hit map when the user first touches a figure.
    struct MuscleHitMap: Sendable {
        private static let width = 96
        private static let height = width * 2
        private let pixels: [Muscle?]

        init(side: RecoverySide, image: (Muscle) -> CGImage?) {
            let width = Self.width
            let height = Self.height
            var pixels = [Muscle?](repeating: nil, count: width * height)
            var strongest = [UInt8](repeating: 80, count: pixels.count)
            for muscle in side.groups {
                guard let layer = image(muscle) else { continue }
                var mask = [UInt8](repeating: 0, count: pixels.count * 4)
                mask.withUnsafeMutableBytes { bytes in
                    guard
                        let canvas = CGContext(
                            data: bytes.baseAddress, width: width, height: height, bitsPerComponent: 8,
                            bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
                            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
                        )
                    else { return }
                    canvas.draw(layer, in: CGRect(x: 0, y: 0, width: width, height: height))
                }
                for i in pixels.indices where mask[i * 4 + 3] > strongest[i] {
                    pixels[i] = muscle
                    strongest[i] = mask[i * 4 + 3]
                }
            }
            self.pixels = pixels
        }

        func muscle(at point: CGPoint, in size: CGSize) -> Muscle? {
            let width = Self.width
            let height = Self.height
            guard size.width > 0, size.height > 0, CGRect(origin: .zero, size: size).contains(point) else { return nil }
            let x = min(width - 1, max(0, Int(point.x / size.width * CGFloat(width))))
            let y = min(height - 1, max(0, Int(point.y / size.height * CGFloat(height))))
            if let direct = pixels[y * width + x] { return direct }

            // Allow a miss of up to 10 points on narrow limbs. On compact
            // maps cap the reach at 1/16 of the figure width so a tap in
            // the space between the lower legs stays on the background.
            let reach = min(CGFloat(width) / 16, 10 * CGFloat(width) / size.width)
            let radius = Int(ceil(reach))
            var best = Int(reach * reach) + 1
            var nearest: Muscle?
            for row in max(0, y - radius)...min(height - 1, y + radius) {
                for column in max(0, x - radius)...min(width - 1, x + radius) {
                    let distance = (row - y) * (row - y) + (column - x) * (column - x)
                    if distance < best, let target = pixels[row * width + column] {
                        best = distance
                        nearest = target
                    }
                }
            }
            return nearest
        }
    }
#endif

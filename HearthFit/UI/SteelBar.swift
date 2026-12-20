import SwiftUI

/// A symbolic, front-on bar. The two blue rims point to the two loading
/// sides. Their widths are decorative and do not prescribe a plate inventory.
struct SteelBar: View, Animatable {
    var draftingLines = false
    /// A single band represents the total load on each sleeve. The setup
    /// illustration uses the full stack before the gym has been chosen.
    nonisolated var loading: Double?
    nonisolated var assembly: Double = 1
    @Environment(\.colorScheme) private var scheme

    nonisolated var animatableData: AnimatablePair<Double, Double> {
        get { .init(loading ?? 0, assembly) }
        set {
            if loading != nil { loading = newValue.first }
            assembly = newValue.second
        }
    }

    var body: some View {
        Canvas { context, size in
            let s = min(size.width / 336, size.height / 108)
            let dark = scheme == .dark
            let shine = dark ? Brand.text : Brand.raised
            let shadow = dark ? Color.black : Brand.text
            let steel = dark ? Brand.control : Brand.secondary
            let blue = Brand.accent
            context.translateBy(x: size.width / 2, y: size.height / 2)
            context.scaleBy(x: s, y: s)
            func rule(_ a: CGPoint, _ b: CGPoint, _ color: Color, _ stroke: CGFloat = 0.65) {
                var path = Path()
                path.move(to: a)
                path.addLine(to: b)
                context.stroke(path, with: .color(color), lineWidth: stroke)
            }
            if draftingLines {
                for i in -20...20 {
                    let x = CGFloat(i) * 10
                    rule(CGPoint(x: x, y: -52), CGPoint(x: x, y: 52), Brand.separator.opacity(0.48))
                }
                for i in -5...5 {
                    let y = CGFloat(i) * 10
                    rule(CGPoint(x: -208, y: y), CGPoint(x: 208, y: y), Brand.separator.opacity(0.45))
                }
                for x: CGFloat in [-60, 60] {
                    for y: CGFloat in [-40, 40] {
                        rule(CGPoint(x: x - 3, y: y), CGPoint(x: x + 3, y: y), Brand.control)
                        rule(CGPoint(x: x, y: y - 3), CGPoint(x: x, y: y + 3), Brand.control)
                    }
                }
            }
            func cylinder(_ frame: CGRect, corner: CGFloat, colors: [Color]) {
                let path = Path(roundedRect: frame, cornerRadius: corner)
                let ink = GraphicsContext.Shading.linearGradient(
                    Gradient(colors: colors),
                    startPoint: CGPoint(x: 0, y: frame.minY), endPoint: CGPoint(x: 0, y: frame.maxY)
                )
                context.fill(path, with: ink)
                context.stroke(path, with: .color(shadow.opacity(0.4)), lineWidth: 0.5)
            }
            let chrome = [steel, shine, Brand.control, Brand.secondary, shadow, steel]
            cylinder(CGRect(x: -113, y: -3.5, width: 226, height: 7), corner: 2, colors: chrome)
            for sign: CGFloat in [-1, 1] {
                for i in 0..<26 {
                    let x = sign * CGFloat(i * 2 + 10)
                    rule(CGPoint(x: x, y: -3), CGPoint(x: x + sign * 2, y: 3), shadow.opacity(0.4), 0.75)
                }
                func frame(_ x: CGFloat, _ w: CGFloat, _ h: CGFloat) -> CGRect {
                    CGRect(x: sign > 0 ? x : -x - w, y: -h/2, width: w, height: h)
                }
                cylinder(frame(82, 81, 13), corner: 2, colors: chrome)
                cylinder(frame(82, 6, 24), corner: 2, colors: chrome)
                cylinder(frame(159, 3, 13), corner: 0.8, colors: chrome)
                if let loading {
                    guard loading > 0 else { continue }
                    let fraction = min(1, loading)
                    let width = min(1, fraction * 18) * 10 + fraction * 39
                    let height = min(1, fraction * 18) * 36 + sqrt(fraction) * 58
                    cylinder(frame(89, width, height), corner: 3, colors: [
                        steel, Brand.separator, Brand.control, Brand.raised, shadow, Brand.raised
                    ])
                    cylinder(frame(89, 5, height), corner: 1.8, colors: [blue, shine, blue, blue.opacity(0.8), blue])
                    cylinder(frame(90 + width, 6, 22), corner: 1.5, colors: chrome)
                    continue
                }
                // Each outer plate travels farther, so the two stacks
                // close symmetrically without passing through one another.
                let gap = max(0, 1 - assembly)
                for (start, w, h) in [(89.0, 15.0, 94.0), (105, 14, 87), (120, 11, 69), (132, 7, 42)] {
                    let x = start + gap * (110 + (start - 89) * 2.5)
                    let rect = frame(x, w, h)
                    cylinder(rect, corner: 3, colors: [steel, Brand.control, Brand.raised, shadow, Brand.raised])
                    cylinder(frame(x + 2, w - 3, h - 1), corner: 2, colors: [
                        steel, Brand.separator, Brand.control, Brand.raised, shadow, Brand.raised
                    ])
                }
                cylinder(frame(89 + 110 * gap, 5, 94), corner: 1.8, colors: [blue, shine, blue, blue.opacity(0.8), blue])
                cylinder(frame(141 + 240 * gap, 6, 22), corner: 1.5, colors: chrome)
            }
        }.accessibilityHidden(true)
    }
}

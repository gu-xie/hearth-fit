import SwiftUI

/// A small, single-stroke drawing of each station using the same 32 pt grid.
struct EquipmentGlyph: Shape {
    let item: Equipment

    func path(in rect: CGRect) -> Path {
        var drawing = Path()
        func stroke(_ points: (CGFloat, CGFloat)...) {
            for (i, pair) in points.enumerated() {
                let point = CGPoint(x: pair.0, y: pair.1)
                if i == 0 { drawing.move(to: point) } else { drawing.addLine(to: point) }
            }
        }
        func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) {
            drawing.addEllipse(in: CGRect(x: x - r, y: y - r, width: r * 2, height: r * 2))
        }
        func box(_ x: CGFloat, _ y: CGFloat, _ w: CGFloat, _ h: CGFloat, _ corner: CGFloat = 1.6) {
            drawing.addRoundedRect(in: CGRect(x: x, y: y, width: w, height: h), cornerSize: CGSize(width: corner, height: corner))
        }
        func seat() {
            stroke((4, 10), (6, 20), (15, 20))
            stroke((10, 20), (10, 27))
            stroke((4, 27), (27, 27))
        }
        switch item {
        case .dumbbells:
            for x: CGFloat in [5, 21] {
                box(x, 4, 6, 24, 2)
                box(x == 5 ? 1 : 27, 9, 4, 14)
            }
            stroke((11, 14), (21, 14))
            stroke((11, 18), (21, 18))
        case .barbell:
            stroke((1, 16), (31, 16))
            for x: CGFloat in [6, 26] {
                box(x - 2, 5, 4, 22)
                stroke((x < 16 ? 2 : 30, 10), (x < 16 ? 2 : 30, 22))
            }
        case .bench:
            box(2, 12, 28, 5)
            for x: CGFloat in [7, 25] {
                stroke((x, 17), (x, 25))
                stroke((x - 3, 25), (x + 3, 25))
            }
        case .rack:
            stroke((6, 28), (6, 4), (26, 4), (26, 28))
            for x: CGFloat in [6, 26] {
                stroke((x - 4, 28), (x + 4, 28))
                stroke((x, 14), (x < 16 ? 10 : 22, 14))
                for y: CGFloat in [9, 19, 23] { circle(x, y, 0.6) }
            }
        case .pullUpBar:
            stroke((2, 12), (6, 8), (26, 8), (30, 12))
            for x: CGFloat in [9, 23] {
                stroke((x, 8), (x, 22))
                stroke((x - 3, 22), (x + 3, 22))
            }
        case .dipBar:
            for x: CGFloat in [4, 19] {
                stroke((x, 27), (x, 11), (x + 9, 5), (x + 9, 21))
                stroke((x - 1, 28), (x + 10, 20))
            }
            stroke((4, 27), (19, 27))
        case .kettlebell:
            box(7, 12, 18, 16, 7)
            stroke((11, 12), (9, 7), (12, 4), (20, 4), (23, 7), (21, 12))
            circle(16, 20, 3)
        case .resistanceBand:
            box(9, 2, 14, 28, 7)
            box(13, 6, 6, 20, 3)
            drawing = drawing.applying(CGAffineTransform(translationX: 16, y: 16).rotated(by: 0.6)
                .translatedBy(x: -16, y: -16))
        case .lowCable, .highCable:
            let y: CGFloat = item == .lowCable ? 24 : 7
            box(19, 4, 8, 24)
            circle(16, y, 2.6)
            stroke((14, y), (6, 16))
            stroke((3, 13), (9, 19))
            for i: CGFloat in [19, 22, 25] { stroke((20, i), (26, i)) }
        case .chestPressMachine:
            seat()
            stroke((21, 27), (21, 12), (16, 12))
            stroke((15, 9), (15, 15))
            stroke((25, 8), (29, 12), (25, 16))
        case .latPulldownMachine:
            stroke((26, 28), (26, 4), (12, 4), (12, 11))
            stroke((3, 14), (6, 11), (18, 11), (21, 14))
            stroke((7, 21), (16, 21))
            stroke((12, 21), (12, 28))
            stroke((6, 28), (29, 28))
        case .rowMachine:
            seat()
            stroke((24, 7), (24, 27))
            stroke((12, 14), (24, 14))
            stroke((12, 10), (12, 18))
            circle(24, 14, 2)
        case .legPressMachine:
            seat()
            stroke((22, 18), (28, 6))
            stroke((24, 14), (28, 21), (28, 27))
        case .legExtensionMachine, .legCurlMachine:
            seat()
            circle(18, 19, 2.2)
            if item == .legCurlMachine {
                stroke((19, 21), (22, 24))
                circle(23, 24, 2.4)
                stroke((12, 15), (17, 15))
            } else {
                stroke((20, 18), (26, 14))
                circle(27, 13, 2.6)
            }
        }
        let scale = min(rect.width, rect.height) / 32
        return drawing.applying(CGAffineTransform(translationX: rect.midX - 16 * scale, y: rect.midY - 16 * scale)
            .scaledBy(x: scale, y: scale))
    }
}

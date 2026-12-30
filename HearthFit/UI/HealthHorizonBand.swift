import SwiftUI

/// Hearth Fit Health v2 Chamfered Horizon Band / Telemetry Vernier.
/// Zero circular rings and zero curved text — displays Readiness along a
/// horizontal 0-100 calibrated rail with 28-day IQR range band, dashed median
/// tick, and precision cursor, or a 7-segment horizontal calibration rail when
/// fewer than 7 baseline nights have been collected.
struct HealthHorizonBand: View {
    let score: Int?
    let iqrLow: Int?
    let iqrHigh: Int?
    let median: Int?
    let tone: HealthDashboard.ReadinessTone
    var buildingNights: Int? = nil

    var body: some View {
        if let buildingNights {
            calibrationRail(nights: buildingNights)
        } else {
            vernierBand
        }
    }

    private func calibrationRail(nights: Int) -> some View {
        let clamped = min(7, max(0, nights))
        return VStack(alignment: .leading, spacing: 6) {
            Text("BASELINE CALIBRATION RAIL · \(clamped)/7 NIGHTS")
                .font(.system(size: 10, weight: .semibold, design: .monospaced))
                .tracking(0.5)
                .foregroundStyle(Brand.secondary)

            HStack(spacing: 6) {
                ForEach(1...7, id: \.self) { day in
                    let lit = day <= clamped
                    VStack(spacing: 4) {
                        RoundedRectangle(cornerRadius: 2.5, style: .continuous)
                            .fill(lit ? Brand.accent : HealthTheme.horizonTrack)
                            .frame(height: 15)
                            .overlay {
                                RoundedRectangle(cornerRadius: 2.5, style: .continuous)
                                    .stroke(
                                        lit ? Brand.accent : HealthTheme.horizonTrackBorder,
                                        style: lit ? StrokeStyle(lineWidth: 1) : StrokeStyle(lineWidth: 1, dash: [3, 2])
                                    )
                            }
                        Text("D\(day)")
                            .font(.system(size: 9.5, weight: .semibold, design: .monospaced))
                            .foregroundStyle(lit ? Brand.text : Brand.control)
                    }
                    .frame(maxWidth: .infinity)
                }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Baseline calibration \(clamped) of 7 nights collected")
        .accessibilityIdentifier("health.horizon.calibrationRail")
    }

    private var vernierBand: some View {
        let color = HealthTheme.readinessColor(for: tone)

        return GeometryReader { geo in
            let padX: CGFloat = 6
            let trackW = max(1, geo.size.width - padX * 2)
            let trackY: CGFloat = 20
            let trackH: CGFloat = 16

            let xFor: (Double) -> CGFloat = { value in
                let clamped = min(100, max(0, value))
                return padX + CGFloat(clamped / 100.0) * trackW
            }

            ZStack(alignment: .topLeading) {
                // 1. Chamfered outer track
                Plate(cut: 4)
                    .fill(HealthTheme.horizonTrack)
                    .frame(width: trackW, height: trackH)
                    .overlay {
                        Plate(cut: 4)
                            .stroke(HealthTheme.horizonTrackBorder, lineWidth: 1)
                    }
                    .offset(x: padX, y: trackY)

                if let score {
                    let curX = xFor(Double(score))

                    // 2. Subtle fill up to cursor
                    Rectangle()
                        .fill(color.opacity(0.16))
                        .frame(width: max(4, curX - padX), height: trackH - 2)
                        .offset(x: padX + 1, y: trackY + 1)

                    // 3. 28-day IQR range band + label (only when canonical IQR exists)
                    if let iqrLo = iqrLow, let iqrHi = iqrHigh {
                        let iqrX1 = xFor(Double(iqrLo))
                        let iqrX2 = xFor(Double(iqrHi))
                        let iqrMid = (iqrX1 + iqrX2) / 2
                        Text("28D IQR \(iqrLo)–\(iqrHi)")
                            .font(.system(size: 9, weight: .semibold, design: .monospaced))
                            .monospacedDigit()
                            .foregroundStyle(Brand.secondary)
                            .position(x: min(max(46, iqrMid), geo.size.width - 46), y: 7)

                        Rectangle()
                            .fill(HealthTheme.horizonIQRFill)
                            .frame(width: max(6, iqrX2 - iqrX1), height: trackH + 2)
                            .overlay {
                                Rectangle()
                                    .stroke(HealthTheme.horizonIQRBorder, lineWidth: 1)
                            }
                            .offset(x: iqrX1, y: trackY - 1)
                    }

                    // 4. Dashed 28-day median reference tick (only when canonical median exists)
                    if let med = median {
                        let medX = xFor(Double(med))
                        Path { path in
                            path.move(to: CGPoint(x: medX, y: trackY - 4))
                            path.addLine(to: CGPoint(x: medX, y: trackY + trackH + 4))
                        }
                        .stroke(
                            HealthTheme.horizonMedian.opacity(0.85),
                            style: StrokeStyle(lineWidth: 1.5, dash: [2.5, 2.5])
                        )
                    }

                    // 5. Precision Vernier Cursor (Needle + Diamond Head)
                    Path { path in
                        path.move(to: CGPoint(x: curX, y: trackY - 5))
                        path.addLine(to: CGPoint(x: curX, y: trackY + trackH + 5))
                    }
                    .stroke(color, lineWidth: 2.6)

                    DiamondShape()
                        .fill(color)
                        .frame(width: 10, height: 10)
                        .overlay {
                            DiamondShape()
                                .stroke(HealthTheme.horizonCursorRing, lineWidth: 1.2)
                        }
                        .position(x: curX, y: trackY - 3)
                } else {
                    Text("NO COMPOSITE SCORE · WAITING FOR ALL 3 INPUTS")
                        .font(.system(size: 9, weight: .semibold, design: .monospaced))
                        .foregroundStyle(Brand.control)
                        .lineLimit(1)
                        .minimumScaleFactor(0.75)
                        .frame(width: trackW - 8, height: trackH)
                        .offset(x: padX + 4, y: trackY)
                }

                // 6. Vernier Ruler Ticks (0...100 step 5; labels at 0, 25, 50, 75, 100)
                Canvas { context, _ in
                    for value in stride(from: 0, through: 100, by: 5) {
                        let x = xFor(Double(value))
                        let major = value % 25 == 0
                        let tickHeight: CGFloat = major ? 6 : 3
                        var tick = Path()
                        tick.move(to: CGPoint(x: x, y: trackY + trackH + 3))
                        tick.addLine(to: CGPoint(x: x, y: trackY + trackH + 3 + tickHeight))
                        context.stroke(
                            tick,
                            with: .color(major ? HealthTheme.horizonTickMajor : HealthTheme.horizonTick),
                            lineWidth: major ? 1.2 : 0.8
                        )
                    }
                }
                .allowsHitTesting(false)

                ForEach([0, 25, 50, 75, 100], id: \.self) { mark in
                    let x = xFor(Double(mark))
                    let adjustedX: CGFloat = mark == 0 ? padX + 6 : (mark == 100 ? geo.size.width - padX - 10 : x)
                    Text("\(mark)")
                        .font(.system(size: 9.5, weight: .medium, design: .monospaced))
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                        .position(x: adjustedX, y: trackY + trackH + 17)
                }
            }
        }
        .frame(height: 62)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(vernierAccessibilityLabel)
        .accessibilityIdentifier("health.horizon.band")
    }

    private var vernierAccessibilityLabel: String {
        if let score {
            var parts = ["Readiness Horizon \(score)"]
            if let lo = iqrLow, let hi = iqrHigh {
                parts.append("28-day typical range \(lo) to \(hi)")
            }
            if let med = median {
                parts.append("median \(med)")
            }
            return parts.joined(separator: ", ")
        }
        return "Readiness Horizon unavailable, waiting for HRV, resting heart rate, and sleep"
    }
}

/// Compact horizontal baseline vernier used inside HRV and Resting HR cards.
struct HealthMiniVernier: View {
    let value: Int?
    let minVal: Double
    let maxVal: Double
    let iqrLow: Int?
    let iqrHigh: Int?
    let median: Int?
    let tint: Color

    var body: some View {
        GeometryReader { geo in
            let pad: CGFloat = 2
            let width = max(1, geo.size.width - pad * 2)
            let span = max(1, maxVal - minVal)
            let xFor: (Double) -> CGFloat = { v in
                let t = min(1, max(0, (v - minVal) / span))
                return pad + CGFloat(t) * width
            }

            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(HealthTheme.horizonTrack)
                    .frame(width: width, height: 6)
                    .overlay {
                        RoundedRectangle(cornerRadius: 2, style: .continuous)
                            .stroke(HealthTheme.horizonTrackBorder, lineWidth: 0.8)
                    }
                    .offset(x: pad)

                if let iqrLow, let iqrHigh {
                    let x1 = xFor(Double(iqrLow))
                    let x2 = xFor(Double(iqrHigh))
                    Rectangle()
                        .fill(HealthTheme.horizonIQRFill)
                        .frame(width: max(4, x2 - x1), height: 8)
                        .overlay {
                            Rectangle()
                                .stroke(HealthTheme.horizonIQRBorder, lineWidth: 0.8)
                        }
                        .offset(x: x1)
                }

                if let median {
                    let mx = xFor(Double(median))
                    Rectangle()
                        .fill(HealthTheme.horizonMedian.opacity(0.75))
                        .frame(width: 1.2, height: 10)
                        .offset(x: mx - 0.6)
                }

                if let value {
                    let cx = xFor(Double(value))
                    RoundedRectangle(cornerRadius: 1, style: .continuous)
                        .fill(tint)
                        .frame(width: 4, height: 13)
                        .offset(x: cx - 2)
                }
            }
            .frame(maxHeight: .infinity)
        }
        .frame(height: 16)
        .accessibilityHidden(true)
    }
}

private struct DiamondShape: Shape {
    func path(in rect: CGRect) -> Path {
        Path { path in
            path.move(to: CGPoint(x: rect.midX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
            path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
            path.addLine(to: CGPoint(x: rect.minX, y: rect.midY))
            path.closeSubpath()
        }
    }
}

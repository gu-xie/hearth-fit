import SwiftUI

/// Linear labeled Readiness Horizon Gauge (zero circular rings).
/// Displays Usual {low}-{high} band ONLY when vault-supplied usualRange exists,
/// major 0 / 50 / 100 scale ticks, numeric score marker, or the 7-block
/// First Week progress bar while building a baseline.
struct HealthV5ReadinessGauge: View {
    let score: Int?
    let band: HealthV5ReadinessBand
    let usualRange: ClosedRange<Int>?
    let usualMedian: Int?
    let buildingNights: Int?
    var justReachedBaseline: Bool = false
    var unavailableCaption: String? = nil

    private var spokenLabel: String {
        HealthV5Accessibility.readinessGaugeLabel(
            score: score,
            band: band,
            usualRange: usualRange,
            buildingNights: buildingNights
        )
    }

    var body: some View {
        Group {
            if score == nil, band == .building, let nights = buildingNights {
                HealthV5FirstWeekBar(
                    recordedNights: nights,
                    totalNights: 7,
                    baselineReady: justReachedBaseline
                )
            } else {
                horizonTrackView
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spokenLabel)
    }

    private var horizonTrackView: some View {
        VStack(alignment: .leading, spacing: 4) {
            // Top annotation row: Usual range (only if provided) + numeric score label
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                if let range = usualRange {
                    Text("Usual \(range.lowerBound)–\(range.upperBound)")
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                } else if let caption = unavailableCaption, score == nil {
                    Text(caption)
                        .font(.caption.weight(.medium))
                        .foregroundStyle(HealthV5Colors.secondary)
                }
                Spacer(minLength: 4)
                if let score {
                    Text("\(score)")
                        .font(.caption.weight(.bold).monospaced())
                        .foregroundStyle(HealthV5Colors.text)
                } else {
                    Text("—")
                        .font(.caption.weight(.bold).monospaced())
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }

            // Chamfered horizontal track + usual range + score marker
            GeometryReader { geo in
                let width = max(geo.size.width, 1)
                let trackHeight: CGFloat = 12
                let centerY: CGFloat = 12

                ZStack(alignment: .leading) {
                    // Base chamfered track
                    Plate(cut: 4)
                        .fill(HealthV5Colors.scaleTrack)
                        .overlay(
                            Plate(cut: 4)
                                .stroke(HealthV5Colors.scaleTrackBorder, lineWidth: 1)
                        )
                        .frame(width: width, height: trackHeight)
                        .position(x: width / 2, y: centerY)

                    // Subtle progress wash up to current score
                    if let score {
                        let frac = CGFloat(min(max(score, 0), 100)) / 100.0
                        Rectangle()
                            .fill(HealthV5Colors.markerAccent(for: band).opacity(0.18))
                            .frame(width: max(0, width * frac), height: trackHeight - 2)
                            .clipShape(Plate(cut: 3))
                            .position(x: (width * frac) / 2, y: centerY)
                    }

                    // Vault-supplied usual range band (never fabricated)
                    if let range = usualRange {
                        let lowX = width * CGFloat(min(max(range.lowerBound, 0), 100)) / 100.0
                        let highX = width * CGFloat(min(max(range.upperBound, 0), 100)) / 100.0
                        let bandWidth = max(4, highX - lowX)

                        Rectangle()
                            .fill(HealthV5Colors.usualRangeFill)
                            .overlay(
                                Rectangle()
                                    .stroke(HealthV5Colors.usualRangeBorder, lineWidth: 1.2)
                            )
                            .frame(width: bandWidth, height: trackHeight + 2)
                            .position(x: lowX + bandWidth / 2, y: centerY)

                        let medianValue = usualMedian ?? ((range.lowerBound + range.upperBound) / 2)
                        let medX = width * CGFloat(min(max(medianValue, 0), 100)) / 100.0
                        Path { path in
                            path.move(to: CGPoint(x: medX, y: centerY - 9))
                            path.addLine(to: CGPoint(x: medX, y: centerY + 9))
                        }
                        .stroke(
                            HealthV5Colors.usualMidpoint.opacity(0.85),
                            style: StrokeStyle(lineWidth: 1.4, dash: [2, 2])
                        )
                    }

                    // Numeric score vertical bar + diamond cursor
                    if let score {
                        let markerX = min(max(width * CGFloat(score) / 100.0, 5), width - 5)
                        let markerColor = HealthV5Colors.markerAccent(for: band)

                        Rectangle()
                            .fill(markerColor)
                            .frame(width: 2.8, height: 20)
                            .position(x: markerX, y: centerY)

                        DiamondShape()
                            .fill(markerColor)
                            .overlay(
                                DiamondShape()
                                    .stroke(HealthV5Colors.cursorRing, lineWidth: 1.2)
                            )
                            .frame(width: 10, height: 10)
                            .position(x: markerX, y: centerY - 7)
                    }
                }
            }
            .frame(height: 24)

            // Major ticks 0 / 50 / 100
            HStack {
                tickColumn(label: "0", alignment: .leading)
                Spacer(minLength: 0)
                tickColumn(label: "50", alignment: .center)
                Spacer(minLength: 0)
                tickColumn(label: "100", alignment: .trailing)
            }
        }
    }

    private func tickColumn(label: String, alignment: HorizontalAlignment) -> some View {
        VStack(alignment: alignment, spacing: 2) {
            Rectangle()
                .fill(HealthV5Colors.scaleTickMajor)
                .frame(width: 1.3, height: 5)
            Text(label)
                .font(.caption2.weight(.semibold).monospacedDigit())
                .foregroundStyle(HealthV5Colors.secondary)
        }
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

/// First-Week 7-night calibration progress bar ("N of 7 nights").
/// Reflows cleanly at AX3 Dynamic Type with zero horizontal overflow.
struct HealthV5FirstWeekBar: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    let recordedNights: Int
    var totalNights: Int = 7
    var baselineReady: Bool = false

    private var clampedNights: Int {
        min(max(recordedNights, 0), totalNights)
    }

    var body: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(alignment: .center, spacing: 10))

        layout {
            HStack(spacing: 4) {
                ForEach(0..<totalNights, id: \.self) { index in
                    let filled = index < clampedNights
                    RoundedRectangle(cornerRadius: 3, style: .continuous)
                        .fill(blockFill(filled: filled))
                        .overlay(
                            RoundedRectangle(cornerRadius: 3, style: .continuous)
                                .stroke(blockBorder(filled: filled), lineWidth: 1.4)
                        )
                        .frame(width: 18, height: 12)
                }
            }
            .accessibilityHidden(true)

            if baselineReady && clampedNights >= totalNights {
                HealthV5StatusTag(
                    text: "\(clampedNights) of \(totalNights) nights · Baseline ready",
                    tone: .success
                )
            } else {
                Text("\(clampedNights) of \(totalNights) nights")
                    .font(.caption.weight(.semibold).monospacedDigit())
                    .foregroundStyle(HealthV5Colors.secondary)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(
            baselineReady && clampedNights >= totalNights
                ? "\(clampedNights) of \(totalNights) nights recorded. Baseline ready."
                : "Readiness baseline building: \(clampedNights) of \(totalNights) nights recorded. Score unavailable."
        )
    }

    private func blockFill(filled: Bool) -> Color {
        guard filled else { return HealthV5Colors.nightEmpty }
        return baselineReady ? HealthV5Colors.success : HealthV5Colors.nightFilled
    }

    private func blockBorder(filled: Bool) -> Color {
        guard filled else { return HealthV5Colors.nightEmptyBorder }
        return baselineReady ? HealthV5Colors.success : HealthV5Colors.nightFilled
    }
}

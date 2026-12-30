import SwiftUI

/// 7d / 30d / 90d Clarity Trends Detail view. Reads strictly through
/// `HealthTrendsRepository` (never computes 90-day trends from phone-only data),
/// renders 28-day IQR reference bands across available metrics, and keeps
/// SDNN and RMSSD strictly separate.
struct HealthTrendsDetailView: View {
    let dashboard: HealthDashboard
    let trendsRepository: any HealthTrendsRepository
    let wide: Bool

    @State private var selectedWindow: TrendWindow
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(
        dashboard: HealthDashboard,
        trendsRepository: any HealthTrendsRepository,
        initialWindow: TrendWindow = .sevenDays,
        wide: Bool
    ) {
        self.dashboard = dashboard
        self.trendsRepository = trendsRepository
        self.wide = wide
        _selectedWindow = State(initialValue: initialWindow)
    }

    var body: some View {
        let bundle = trendsRepository.trends(for: selectedWindow)

        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HealthDetailHeader(
                    title: "Clarity Trends",
                    subtitle: "28-day IQR bands · Local readouts",
                    wide: wide
                )

                HStack(alignment: .center, spacing: 10) {
                    HealthWindowSegmentedControl(
                        selection: $selectedWindow,
                        reduceMotion: reduceMotion,
                        idPrefix: "health.trends.window"
                    )
                    Spacer(minLength: 8)
                    Text("Shaded = 28d IQR")
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }

                if let bundle {
                    // 1. Readiness Trend
                    if let readiness = bundle.readiness {
                        trendCard(
                            title: "READINESS",
                            trailingCaption: readiness.sourceCaption,
                            series: readiness,
                            strokeColor: Brand.success,
                            extraReference: nil
                        )
                    }

                    // 2. Sleep Duration Trend (with single global sleep goal dashed line)
                    if let sleep = bundle.sleep {
                        trendCard(
                            title: "SLEEP DURATION (HRS)",
                            trailingCaption: "Goal \(dashboard.sleepGoalFormatted)",
                            series: sleep,
                            strokeColor: HealthTheme.sleepCore,
                            extraReference: HealthTrendReference(
                                value: dashboard.sleepGoalHours,
                                label: "Goal \(dashboard.sleepGoalFormatted)"
                            )
                        )
                    }

                    // 3. Strength-Aware Strain Trend
                    if let strain = bundle.strain {
                        trendCard(
                            title: "STRAIN (LINEAR LOAD)",
                            trailingCaption: strain.sourceCaption,
                            series: strain,
                            strokeColor: HealthTheme.strainStrength,
                            extraReference: nil
                        )
                    }

                    // 4. HRV — Strictly Separated SDNN vs RMSSD (render only available series)
                    if bundle.hrvSDNN != nil || bundle.hrvRMSSD != nil {
                        HealthCard(padding: 14) {
                            VStack(alignment: .leading, spacing: 10) {
                                HStack(alignment: .center, spacing: 8) {
                                    IndexLabel("HRV · STRICTLY SEPARATED")
                                    Spacer(minLength: 8)
                                    HealthChip(text: "Never merged", tone: .neutral, compact: true)
                                }

                                Text("SDNN and RMSSD use different mathematical formulas and keep separate 28-day baselines.")
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                                    .fixedSize(horizontal: false, vertical: true)

                                if let hrvSDNN = bundle.hrvSDNN {
                                    VStack(alignment: .leading, spacing: 6) {
                                        HStack {
                                            IndexLabel(
                                                hrvSDNN.sourceCaption.isEmpty ? "SDNN" : hrvSDNN.sourceCaption.uppercased(),
                                                tint: HealthTheme.hrvSDNN
                                            )
                                            Spacer(minLength: 8)
                                            Text("28d med \(Int(hrvSDNN.median28d.rounded())) ms")
                                                .font(.caption)
                                                .monospacedDigit()
                                                .foregroundStyle(Brand.secondary)
                                        }
                                        HealthTrendChartView(
                                            series: hrvSDNN,
                                            strokeColor: HealthTheme.hrvSDNN
                                        )
                                        Text(hrvSDNN.readout)
                                            .font(.caption)
                                            .foregroundStyle(Brand.text)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                }

                                if bundle.hrvSDNN != nil && bundle.hrvRMSSD != nil {
                                    Rule()
                                }

                                if let hrvRMSSD = bundle.hrvRMSSD {
                                    VStack(alignment: .leading, spacing: 6) {
                                        HStack {
                                            IndexLabel(
                                                hrvRMSSD.sourceCaption.isEmpty ? "RMSSD" : hrvRMSSD.sourceCaption.uppercased(),
                                                tint: HealthTheme.hrvRMSSD
                                            )
                                            Spacer(minLength: 8)
                                            Text("28d med \(Int(hrvRMSSD.median28d.rounded())) ms")
                                                .font(.caption)
                                                .monospacedDigit()
                                                .foregroundStyle(Brand.secondary)
                                        }
                                        HealthTrendChartView(
                                            series: hrvRMSSD,
                                            strokeColor: HealthTheme.hrvRMSSD
                                        )
                                        Text(hrvRMSSD.readout)
                                            .font(.caption)
                                            .foregroundStyle(Brand.text)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                }
                            }
                        }
                        .accessibilityIdentifier("health.trends.hrvSeparated")
                    }

                    // 5. Resting Heart Rate Trend
                    if let restingHR = bundle.restingHR {
                        trendCard(
                            title: "RESTING HEART RATE (BPM)",
                            trailingCaption: restingHR.sourceCaption,
                            series: restingHR,
                            strokeColor: HealthTheme.rhr,
                            extraReference: nil
                        )
                    }
                } else {
                    HealthCard(padding: 14) {
                        VStack(alignment: .leading, spacing: 6) {
                            IndexLabel("VAULT TREND HISTORY")
                            Text("No \(selectedWindow.rawValue) trend history synced yet")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(Brand.text)
                            Text("7d, 30d, and 90d Clarity Trends read from synced Vault history rather than phone-only data. Values stay empty rather than showing 0.")
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }

                Text("Local trend summary · Zero cloud AI · Training estimate · Not medical advice")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .padding(.top, 2)
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, HealthTheme.bottomClearance)
        }
        .pageSurface()
        .modifier(CompactInlineNavModifier(wide: wide))
        .accessibilityIdentifier("health.detail.trends")
    }

    private func trendCard(
        title: String,
        trailingCaption: String,
        series: TrendSeries,
        strokeColor: Color,
        extraReference: HealthTrendReference?
    ) -> some View {
        HealthCard(padding: 14) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    IndexLabel(title)
                    Spacer(minLength: 8)
                    Text(trailingCaption)
                        .font(.caption)
                        .monospacedDigit()
                        .foregroundStyle(Brand.secondary)
                }

                HealthTrendChartView(
                    series: series,
                    strokeColor: strokeColor,
                    extraReference: extraReference
                )

                Text(series.readout)
                    .font(.caption)
                    .foregroundStyle(Brand.text)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

struct HealthTrendReference: Equatable {
    let value: Double
    let label: String
}

/// Shared compact segmented switcher for 7d / 30d / 90d trend windows.
struct HealthWindowSegmentedControl: View {
    @Binding var selection: TrendWindow
    let reduceMotion: Bool
    let idPrefix: String

    var body: some View {
        HStack(spacing: 2) {
            ForEach(TrendWindow.allCases, id: \.self) { window in
                let active = selection == window
                Button {
                    withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                        selection = window
                    }
                } label: {
                    Text(window.rawValue)
                        .font(.caption.weight(active ? .semibold : .medium))
                        .foregroundStyle(active ? Brand.accent : Brand.secondary)
                        .padding(.horizontal, 11)
                        .padding(.vertical, 6)
                        .background(
                            active ? Brand.raised : Color.clear,
                            in: RoundedRectangle(cornerRadius: 6, style: .continuous)
                        )
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
                .accessibilityIdentifier("\(idPrefix).\(window.rawValue)")
            }
        }
        .padding(3)
        .background(Brand.canvas, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(Brand.separator, lineWidth: 1)
        }
    }
}

/// Precision local trend chart with shaded 28-day IQR band, dashed 28-day
/// median line, optional goal reference line, and crisp polyline + end marker.
struct HealthTrendChartView: View {
    let series: TrendSeries
    let strokeColor: Color
    var extraReference: HealthTrendReference? = nil

    var body: some View {
        let vals = series.values
        let labels = series.labels
        let refVal = extraReference?.value ?? series.median28d
        let minRaw = min(vals.min() ?? series.iqrLow, series.iqrLow, series.median28d, refVal)
        let maxRaw = max(vals.max() ?? series.iqrHigh, series.iqrHigh, series.median28d, refVal)
        let span = max(1.0, maxRaw - minRaw)
        let lo = minRaw - span * 0.22
        let hi = maxRaw + span * 0.22

        GeometryReader { geo in
            let w = max(1, geo.size.width)
            let h = max(1, geo.size.height)
            let pL: CGFloat = 30
            let pR: CGFloat = 10
            let pT: CGFloat = 14
            let pB: CGFloat = 22
            let plotW = max(1, w - pL - pR)
            let plotH = max(1, h - pT - pB)

            let xAt: (Int) -> CGFloat = { idx in
                guard vals.count > 1 else { return pL }
                return pL + CGFloat(idx) / CGFloat(vals.count - 1) * plotW
            }
            let yAt: (Double) -> CGFloat = { value in
                let t = (value - lo) / max(0.0001, hi - lo)
                return pT + CGFloat(1.0 - t) * plotH
            }

            let yIqrTop = yAt(series.iqrHigh)
            let yIqrBot = yAt(series.iqrLow)
            let yMed = yAt(series.median28d)

            ZStack(alignment: .topLeading) {
                Canvas { context, _ in
                    // 1. Shaded 28-day IQR band
                    let iqrRect = CGRect(
                        x: pL,
                        y: yIqrTop,
                        width: plotW,
                        height: max(4, yIqrBot - yIqrTop)
                    )
                    context.fill(Path(iqrRect), with: .color(HealthTheme.vitalsBandFill))
                    context.stroke(Path(iqrRect), with: .color(HealthTheme.vitalsBandStroke), lineWidth: 0.8)

                    // 2. Dashed 28-day median line
                    var medPath = Path()
                    medPath.move(to: CGPoint(x: pL, y: yMed))
                    medPath.addLine(to: CGPoint(x: w - pR, y: yMed))
                    context.stroke(
                        medPath,
                        with: .color(HealthTheme.horizonMedian.opacity(0.65)),
                        style: StrokeStyle(lineWidth: 1, dash: [3, 3])
                    )

                    // 3. Optional extra reference (e.g., Global Sleep Goal)
                    if let extraReference {
                        let yRef = yAt(extraReference.value)
                        var refPath = Path()
                        refPath.move(to: CGPoint(x: pL, y: yRef))
                        refPath.addLine(to: CGPoint(x: w - pR, y: yRef))
                        context.stroke(
                            refPath,
                            with: .color(Brand.caution),
                            style: StrokeStyle(lineWidth: 1.1, dash: [3, 3])
                        )
                    }

                    // 4. Series polyline
                    if !vals.isEmpty {
                        var linePath = Path()
                        for (idx, value) in vals.enumerated() {
                            let pt = CGPoint(x: xAt(idx), y: yAt(value))
                            if idx == 0 {
                                linePath.move(to: pt)
                            } else {
                                linePath.addLine(to: pt)
                            }
                        }
                        context.stroke(
                            linePath,
                            with: .color(strokeColor),
                            style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round)
                        )

                        // 5. Data point dots (hollow earlier, filled latest)
                        for (idx, value) in vals.enumerated() {
                            let isLast = idx == vals.count - 1
                            let radius: CGFloat = isLast ? 4.2 : 2.6
                            let center = CGPoint(x: xAt(idx), y: yAt(value))
                            let dotRect = CGRect(
                                x: center.x - radius,
                                y: center.y - radius,
                                width: radius * 2,
                                height: radius * 2
                            )
                            context.fill(
                                Path(ellipseIn: dotRect),
                                with: .color(isLast ? strokeColor : Brand.surface)
                            )
                            context.stroke(
                                Path(ellipseIn: dotRect),
                                with: .color(strokeColor),
                                lineWidth: 1.8
                            )
                        }
                    }
                }
                .allowsHitTesting(false)

                // Left median label
                Text(formattedMedian(series.median28d))
                    .font(.system(size: 9, weight: .medium, design: .monospaced))
                    .monospacedDigit()
                    .foregroundStyle(Brand.secondary)
                    .position(x: 13, y: yMed)

                // Optional extra reference label (top-right aligned)
                if let extraReference {
                    let yRef = yAt(extraReference.value)
                    Text(extraReference.label)
                        .font(.system(size: 8.5, weight: .semibold, design: .monospaced))
                        .monospacedDigit()
                        .foregroundStyle(Brand.caution)
                        .position(x: w - pR - 26, y: max(7, yRef - 7))
                }

                // X-axis tick labels
                ForEach(Array(labels.enumerated()), id: \.offset) { idx, label in
                    if shouldShowLabel(index: idx, count: labels.count) {
                        Text(label)
                            .font(.system(size: 9, weight: .medium, design: .monospaced))
                            .foregroundStyle(Brand.secondary)
                            .position(x: xAt(idx), y: h - 7)
                    }
                }
            }
        }
        .frame(height: 112)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(accessibilitySummary)
    }

    private func shouldShowLabel(index: Int, count: Int) -> Bool {
        if count <= 7 { return true }
        return index % 2 == 0 || index == count - 1
    }

    private func formattedMedian(_ value: Double) -> String {
        if value.rounded() == value {
            return String(Int(value))
        }
        return String(format: "%.1f", value)
    }

    private var accessibilitySummary: String {
        let latest = series.values.last.map(formattedMedian) ?? "—"
        return "\(series.metric.rawValue) \(series.window.rawValue) trend, latest \(latest) \(series.unit), 28-day median \(formattedMedian(series.median28d)), \(series.readout)"
    }
}

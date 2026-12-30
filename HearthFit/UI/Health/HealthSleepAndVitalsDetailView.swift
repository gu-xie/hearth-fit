import SwiftUI

/// Sleep Detail view: canonical main overnight sleep with optional
/// overlap-deduplication metadata, strictly separate daytime naps, 7-day
/// sleep vs single global goal bar chart, and one-tap Why?.
struct HealthSleepDetailView: View {
    @Binding var dashboard: HealthDashboard
    let wide: Bool
    let onOpenWhy: (HealthDashboard.WhyTopic) -> Void

    var body: some View {
        let sleep = dashboard.sleep

        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HealthDetailHeader(
                    title: "Sleep",
                    subtitle: "Overnight stages & nap separation",
                    wide: wide,
                    whyTopic: dashboard.canExplain(.sleep) ? .sleep : nil,
                    onOpenWhy: onOpenWhy
                )

                // Entry 1: Main Overnight Sleep
                HealthCard(padding: 14) {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(alignment: .center, spacing: 8) {
                            IndexLabel("ENTRY 1 · MAIN SLEEP")
                            Spacer(minLength: 8)
                            HealthChip(text: "Goal \(dashboard.sleepGoalFormatted)", tone: .accent, compact: true)
                        }

                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Text(sleep.mainDurationText ?? "—")
                                .font(.system(size: 40, weight: .semibold))
                                .monospacedDigit()
                                .tracking(-0.8)
                                .foregroundStyle(sleep.mainDurationText == nil ? Brand.control : Brand.text)
                                .accessibilityIdentifier("health.sleep.mainDuration")
                            Spacer(minLength: 8)
                            Text(mainSleepSubtext(sleep))
                                .font(.caption)
                                .monospacedDigit()
                                .foregroundStyle(Brand.secondary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.88)
                                .multilineTextAlignment(.trailing)
                        }

                        if let stages = sleep.stages {
                            HealthSleepStageBar(stages: stages, height: 14)

                            LazyVGrid(
                                columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)],
                                spacing: 8
                            ) {
                                sleepStageTile(
                                    label: "Deep",
                                    color: HealthTheme.sleepDeep,
                                    duration: stages.deepText,
                                    percent: stages.deepPercent
                                )
                                sleepStageTile(
                                    label: "Core",
                                    color: HealthTheme.sleepCore,
                                    duration: stages.coreText,
                                    percent: stages.corePercent
                                )
                                sleepStageTile(
                                    label: "REM",
                                    color: HealthTheme.sleepREM,
                                    duration: stages.remText,
                                    percent: stages.remPercent
                                )
                                sleepStageTile(
                                    label: "Awake",
                                    color: HealthTheme.sleepAwake,
                                    duration: stages.awakeText,
                                    percent: stages.awakePercent
                                )
                            }
                        } else {
                            Text(sleep.unavailableReason ?? "No overnight sleep stages available.")
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                }

                // 7-Day Sleep vs Single Global Goal
                if !sleep.sevenDayHours.isEmpty {
                    HealthCard(padding: 14) {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                IndexLabel("7-DAY SLEEP VS GOAL")
                                Spacer(minLength: 8)
                                Text("Dashed: \(dashboard.sleepGoalFormatted)")
                                    .font(.caption)
                                    .monospacedDigit()
                                    .foregroundStyle(Brand.secondary)
                            }

                            SleepSevenDayBarChart(
                                days: sleep.sevenDayHours,
                                goalHours: dashboard.sleepGoalHours,
                                goalLabel: dashboard.sleepGoalFormatted
                            )
                        }
                    }
                }

                // Overlap Deduplication / Canonical Source Card (only when canonical metadata exists)
                if sleep.mainMinutes != nil {
                    if let overlapNote = sleep.overlapNote, !overlapNote.isEmpty {
                        HealthCard(padding: 14) {
                            VStack(alignment: .leading, spacing: 6) {
                                IndexLabel("OVERLAP DEDUPLICATION")
                                if let primarySource = sleep.primarySource, !primarySource.isEmpty {
                                    Text("Primary source: \(primarySource)")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Brand.text)
                                }
                                Text(overlapNote)
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    } else if let collapsedSource = sleep.collapsedSource, !collapsedSource.isEmpty {
                        HealthCard(padding: 14) {
                            VStack(alignment: .leading, spacing: 6) {
                                IndexLabel("OVERLAP DEDUPLICATION")
                                if let primarySource = sleep.primarySource, !primarySource.isEmpty {
                                    Text("Primary source: \(primarySource)")
                                        .font(.subheadline.weight(.semibold))
                                        .foregroundStyle(Brand.text)
                                }
                                Text("Overlapping sleep from \(collapsedSource) was collapsed into this entry.")
                                    .font(.caption)
                                    .foregroundStyle(Brand.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    } else if let primarySource = sleep.primarySource, !primarySource.isEmpty {
                        HealthCard(padding: 14) {
                            VStack(alignment: .leading, spacing: 6) {
                                IndexLabel("SLEEP SOURCE")
                                Text("Primary source: \(primarySource)")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.text)
                            }
                        }
                    }
                }

                // Entry 2+: Strictly Separate Daytime Naps
                ForEach(Array(sleep.naps.enumerated()), id: \.element.id) { index, nap in
                    HealthCard(padding: 14) {
                        VStack(alignment: .leading, spacing: 6) {
                            HStack(alignment: .center, spacing: 8) {
                                IndexLabel("ENTRY \(index + 2) · DAYTIME NAP")
                                Spacer(minLength: 8)
                                HealthChip(text: "Separate entry", tone: .neutral, compact: true)
                            }
                            Text("\(nap.durationText) \(nap.title)")
                                .font(.headline)
                                .monospacedDigit()
                                .foregroundStyle(Brand.text)
                            Text("\(nap.windowText) · \(nap.source) · Logged separately from main overnight sleep.")
                                .font(.caption)
                                .monospacedDigit()
                                .foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .accessibilityIdentifier("health.sleep.nap.\(nap.id)")
                }

                Text("Training estimate · Not medical advice")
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
        .accessibilityIdentifier("health.detail.sleep")
    }

    private func mainSleepSubtext(_ sleep: HealthDashboard.SleepSnapshot) -> String {
        if let eff = sleep.efficiencyPercent, let inBed = sleep.inBedText {
            return "\(eff)% eff · \(inBed) in bed"
        }
        return sleep.unavailableReason ?? "No nights synced yet"
    }

    private func sleepStageTile(label: String, color: Color, duration: String, percent: Int) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 5) {
                HealthLegendDot(color: color)
                Text(label)
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
            }
            Text("\(duration) (\(percent)%)")
                .font(.subheadline.weight(.semibold))
                .monospacedDigit()
                .foregroundStyle(Brand.text)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
    }
}

/// 7-day sleep bar chart with a dashed horizontal global sleep goal reference.
private struct SleepSevenDayBarChart: View {
    let days: [HealthDashboard.DayHours]
    let goalHours: Double
    let goalLabel: String

    var body: some View {
        GeometryReader { geo in
            let w = max(1, geo.size.width)
            let h = max(1, geo.size.height)
            let pL: CGFloat = 32
            let pR: CGFloat = 8
            let pT: CGFloat = 12
            let pB: CGFloat = 22
            let plotW = max(1, w - pL - pR)
            let plotH = max(1, h - pT - pB)
            let maxHours: Double = 10.0
            let gap: CGFloat = 10
            let count = max(1, days.count)
            let barW = max(8, (plotW - gap * CGFloat(count - 1)) / CGFloat(count))
            let yGoal = pT + CGFloat(1.0 - min(maxHours, goalHours) / maxHours) * plotH

            ZStack(alignment: .topLeading) {
                Canvas { context, _ in
                    for (idx, day) in days.enumerated() {
                        let x = pL + CGFloat(idx) * (barW + gap)
                        let frac = min(1.0, max(0.0, day.hours / maxHours))
                        let bh = CGFloat(frac) * plotH
                        let y = pT + plotH - bh
                        let isLatest = idx == days.count - 1
                        let metGoal = day.hours >= goalHours
                        let color: Color = isLatest ? Brand.accent : (metGoal ? Brand.success : HealthTheme.sleepCore)
                        let rect = CGRect(x: x, y: y, width: barW, height: bh)
                        context.fill(
                            Path(roundedRect: rect, cornerRadius: 3),
                            with: .color(color.opacity(isLatest ? 1.0 : 0.7))
                        )
                    }

                    var goalPath = Path()
                    goalPath.move(to: CGPoint(x: pL, y: yGoal))
                    goalPath.addLine(to: CGPoint(x: w - pR, y: yGoal))
                    context.stroke(
                        goalPath,
                        with: .color(Brand.caution),
                        style: StrokeStyle(lineWidth: 1.3, dash: [3, 3])
                    )
                }
                .allowsHitTesting(false)

                Text(goalLabel)
                    .font(.system(size: 8.5, weight: .semibold, design: .monospaced))
                    .monospacedDigit()
                    .foregroundStyle(Brand.caution)
                    .position(x: 15, y: yGoal)

                ForEach(Array(days.enumerated()), id: \.element.id) { idx, day in
                    let x = pL + CGFloat(idx) * (barW + gap) + barW / 2
                    Text(day.label)
                        .font(.system(size: 9, weight: .medium, design: .monospaced))
                        .foregroundStyle(Brand.secondary)
                        .position(x: x, y: h - 7)
                }
            }
        }
        .frame(height: 118)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("7-day sleep compared against \(goalLabel) global goal")
    }
}

/// HRV & Resting HR Detail view with strict SDNN vs RMSSD baseline
/// separation and canonical source attribution only when backed by real data.
struct HealthVitalsDetailView: View {
    enum HRVMethod: String, CaseIterable, Hashable {
        case sdnn
        case rmssd
    }

    let dashboard: HealthDashboard
    let trendsRepository: any HealthTrendsRepository
    let wide: Bool
    let onOpenWhy: (HealthDashboard.WhyTopic) -> Void

    @State private var selectedWindow: TrendWindow = .sevenDays
    @State private var selectedMethod: HRVMethod = .sdnn
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private func methodLabel(for method: HRVMethod) -> String {
        switch method {
        case .sdnn:
            if let source = dashboard.vitals.hrvSDNNSource, !source.isEmpty {
                return "SDNN · \(source)"
            }
            return "SDNN"
        case .rmssd:
            if let source = dashboard.vitals.hrvRMSSDSource, !source.isEmpty {
                return "RMSSD · \(source)"
            }
            return "RMSSD"
        }
    }

    var body: some View {
        let bundle = trendsRepository.trends(for: selectedWindow)
        let hasRMSSD = dashboard.vitals.hrvRMSSD != nil || bundle?.hrvRMSSD != nil
        let effectiveMethod: HRVMethod = hasRMSSD ? selectedMethod : .sdnn
        let isSDNN = effectiveMethod == .sdnn
        let hrvValue = isSDNN ? dashboard.vitals.hrvSDNN : dashboard.vitals.hrvRMSSD
        let hrvSubtitle: String = {
            if isSDNN {
                return hrvValue != nil ? dashboard.vitals.hrvSDNNSubtitle : dashboard.hrvSDNNUnavailableReason
            }
            return hrvValue != nil ? dashboard.vitals.hrvRMSSDSubtitle : dashboard.hrvRMSSDUnavailableReason
        }()
        let hrvColor = isSDNN ? HealthTheme.hrvSDNN : HealthTheme.hrvRMSSD
        let hrvSeries = isSDNN ? bundle?.hrvSDNN : bundle?.hrvRMSSD
        let hrvHeader: String = {
            if isSDNN {
                return dashboard.vitals.hrvSDNNSource.map { "HRV · SDNN (\($0.uppercased()))" } ?? "HRV · SDNN"
            }
            return dashboard.vitals.hrvRMSSDSource.map { "HRV · RMSSD (\($0.uppercased()))" } ?? "HRV · RMSSD"
        }()
        let rhrHeader = dashboard.vitals.rhrSource.map { "OVERNIGHT RESTING HR (\($0.uppercased()))" } ?? "OVERNIGHT RESTING HR"
        let rhrSubtitle = dashboard.vitals.rhrBPM != nil ? dashboard.vitals.rhrSubtitle : dashboard.rhrUnavailableReason

        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HealthDetailHeader(
                    title: "HRV & Resting HR",
                    subtitle: "Overnight baseline telemetry",
                    wide: wide,
                    whyTopic: dashboard.canExplain(.hrv) ? .hrv : nil,
                    onOpenWhy: onOpenWhy
                )

                // Range + HRV Method Switchers (wraps cleanly at narrow widths)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        HealthWindowSegmentedControl(
                            selection: $selectedWindow,
                            reduceMotion: reduceMotion,
                            idPrefix: "health.vitals.window"
                        )
                        if hasRMSSD {
                            Spacer(minLength: 4)
                            hrvMethodSwitcher
                        }
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        HealthWindowSegmentedControl(
                            selection: $selectedWindow,
                            reduceMotion: reduceMotion,
                            idPrefix: "health.vitals.window"
                        )
                        if hasRMSSD {
                            hrvMethodSwitcher
                        }
                    }
                }

                // Strict Method Separation Guarantee Banner
                HealthCard(tone: .accent, padding: 12) {
                    (Text("Method separation guarantee: ")
                        .fontWeight(.semibold)
                        .foregroundStyle(Brand.text)
                     + Text("SDNN and RMSSD are different mathematical methods and are never merged into one baseline.")
                        .foregroundStyle(Brand.text))
                    .font(.caption)
                    .fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityIdentifier("health.vitals.methodSeparation")

                // HRV Card (Strictly SDNN or Strictly RMSSD)
                HealthCard(padding: 14) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(alignment: .top, spacing: 10) {
                            VStack(alignment: .leading, spacing: 4) {
                                IndexLabel(hrvHeader)
                                Text(hrvValue.map { "\($0) ms" } ?? "—")
                                    .font(.title.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(hrvValue == nil ? Brand.control : hrvColor)
                                    .accessibilityIdentifier("health.vitals.hrvValue")
                            }
                            Spacer(minLength: 8)
                            if hrvValue != nil {
                                HealthWhyPill(action: { onOpenWhy(.hrv) }, identifier: "health.vitals.why.hrv")
                            }
                        }

                        if let hrvSeries, hrvValue != nil {
                            HealthTrendChartView(series: hrvSeries, strokeColor: hrvColor)
                            Text(hrvSeries.readout)
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        } else {
                            Text(hrvSubtitle)
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                }

                // Overnight Resting HR Card
                HealthCard(padding: 14) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(alignment: .top, spacing: 10) {
                            VStack(alignment: .leading, spacing: 4) {
                                IndexLabel(rhrHeader)
                                Text(dashboard.vitals.rhrBPM.map { "\($0) bpm" } ?? "—")
                                    .font(.title.weight(.semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(dashboard.vitals.rhrBPM == nil ? Brand.control : HealthTheme.rhr)
                                    .accessibilityIdentifier("health.vitals.rhrValue")
                            }
                            Spacer(minLength: 8)
                            if dashboard.canExplain(.rhr) {
                                HealthWhyPill(action: { onOpenWhy(.rhr) }, identifier: "health.vitals.why.rhr")
                            }
                        }

                        if let rhrSeries = bundle?.restingHR, dashboard.vitals.rhrBPM != nil {
                            HealthTrendChartView(series: rhrSeries, strokeColor: HealthTheme.rhr)
                            Text(rhrSeries.readout)
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        } else {
                            Text(rhrSubtitle)
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                }

                Text("Training estimate · Not medical advice")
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
        .accessibilityIdentifier("health.detail.vitals")
    }

    private var hrvMethodSwitcher: some View {
        HStack(spacing: 2) {
            ForEach(HRVMethod.allCases, id: \.self) { method in
                let active = selectedMethod == method
                Button {
                    withAnimation(HealthTheme.microAnimation(reduceMotion: reduceMotion)) {
                        selectedMethod = method
                    }
                } label: {
                    Text(methodLabel(for: method))
                        .font(.caption.weight(active ? .semibold : .medium))
                        .foregroundStyle(active ? Brand.accent : Brand.secondary)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 6)
                        .background(
                            active ? Brand.raised : Color.clear,
                            in: RoundedRectangle(cornerRadius: 6, style: .continuous)
                        )
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
                .accessibilityIdentifier("health.vitals.method.\(method.rawValue)")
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

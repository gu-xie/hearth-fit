import SwiftUI

// MARK: - Formatting & Visual Micro-Components

enum HealthV5EffortCopy {
    static func label(for rating: Int) -> String {
        switch min(max(rating, 1), 10) {
        case 1: "Very easy"
        case 2: "Light recovery"
        case 3: "Easy and steady"
        case 4: "Comfortable"
        case 5: "Moderate (default)"
        case 6: "Somewhat hard"
        case 7: "Hard work"
        case 8: "Very hard"
        case 9: "Nearly all-out"
        default: "All-out effort"
        }
    }
}

enum HealthV5BedtimeFormatter {
    /// Computes target bedtime live from the primary sleep session's wake minute
    /// minus the current global sleep goal, falling back to vault targetTimeText.
    static func targetBedtimeText(
        bedtime: HealthV5BedtimeSummary,
        primarySleep: HealthV5SleepSession?
    ) -> String {
        guard bedtime.targetTimeText != nil || primarySleep != nil else {
            return "—"
        }
        if let primarySleep {
            let wakeMod = ((primarySleep.endMinute % 1440) + 1440) % 1440
            let targetMod = ((wakeMod - bedtime.sleepGoal.minutes) % 1440 + 1440) % 1440
            return formatLowercase12Hour(minutesFromMidnight: targetMod)
        }
        if let wakeText = bedtime.wakeTimeText,
           let wakeMinutes = parse12HourMinutes(wakeText) {
            let targetMod = ((wakeMinutes - bedtime.sleepGoal.minutes) % 1440 + 1440) % 1440
            return formatLowercase12Hour(minutesFromMidnight: targetMod)
        }
        return bedtime.targetTimeText ?? "—"
    }

    static func formatLowercase12Hour(minutesFromMidnight: Int) -> String {
        let clamped = ((minutesFromMidnight % 1440) + 1440) % 1440
        let hour24 = clamped / 60
        let minute = clamped % 60
        let period = hour24 >= 12 ? "pm" : "am"
        let hour12 = hour24 % 12 == 0 ? 12 : hour24 % 12
        return String(format: "%d:%02d %@", hour12, minute, period)
    }

    private static func parse12HourMinutes(_ text: String) -> Int? {
        let cleaned = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let isPM = cleaned.hasSuffix("pm")
        let isAM = cleaned.hasSuffix("am")
        guard isPM || isAM else { return nil }
        let core = cleaned
            .replacingOccurrences(of: "am", with: "")
            .replacingOccurrences(of: "pm", with: "")
            .trimmingCharacters(in: .whitespaces)
        let parts = core.split(separator: ":")
        guard parts.count == 2, let hourRaw = Int(parts[0]), let minute = Int(parts[1]),
              (1...12).contains(hourRaw), (0...59).contains(minute) else {
            return nil
        }
        var hour24 = hourRaw % 12
        if isPM { hour24 += 12 }
        return hour24 * 60 + minute
    }
}

/// Compact horizontal stage bar for overnight sleep sessions with detailed stages.
struct HealthV5SleepStageBar: View {
    let session: HealthV5SleepSession
    var height: CGFloat = 10

    private var segments: [(Color, Double)] {
        let deep = Double(max(session.deepMinutes ?? 0, 0))
        let core = Double(max(session.coreMinutes ?? 0, 0))
        let rem = Double(max(session.remMinutes ?? 0, 0))
        let awake = Double(max(session.awakeMinutes ?? 0, 0))
        let total = deep + core + rem + awake
        guard total > 0 else { return [] }
        return [
            (HealthV5Colors.sleepDeep, deep / total),
            (HealthV5Colors.sleepCore, core / total),
            (HealthV5Colors.sleepRem, rem / total),
            (HealthV5Colors.sleepAwake, awake / total)
        ].filter { $0.1 > 0 }
    }

    var body: some View {
        if !segments.isEmpty {
            GeometryReader { geo in
                let gap: CGFloat = 2
                let usable = max(0, geo.size.width - gap * CGFloat(max(segments.count - 1, 0)))
                HStack(spacing: gap) {
                    ForEach(Array(segments.enumerated()), id: \.offset) { _, segment in
                        RoundedRectangle(cornerRadius: 3, style: .continuous)
                            .fill(segment.0)
                            .frame(width: max(4, usable * segment.1), height: height)
                    }
                }
            }
            .frame(height: height)
            .accessibilityHidden(true)
        }
    }
}

/// Compact linear vernier scale showing today's value against a vault-supplied usual range.
/// Renders nothing fabricated when usualRange is nil.
struct HealthV5MiniVernierBar: View {
    let value: Int?
    let usualRange: ClosedRange<Int>?
    let usualMedian: Int?
    let tint: Color

    var body: some View {
        if let usualRange {
            let span = max(usualRange.upperBound - usualRange.lowerBound, 4)
            let domainMin = Double(min(usualRange.lowerBound - span, value ?? usualRange.lowerBound) - 2)
            let domainMax = Double(max(usualRange.upperBound + span, value ?? usualRange.upperBound) + 2)
            let totalSpan = max(domainMax - domainMin, 1)

            GeometryReader { geo in
                let width = max(geo.size.width, 1)
                let centerY = geo.size.height / 2
                let lowX = width * CGFloat((Double(usualRange.lowerBound) - domainMin) / totalSpan)
                let highX = width * CGFloat((Double(usualRange.upperBound) - domainMin) / totalSpan)
                let bandW = max(6, highX - lowX)

                ZStack(alignment: .leading) {
                    RoundedRectangle(cornerRadius: 3, style: .continuous)
                        .fill(HealthV5Colors.scaleTrack)
                        .overlay(
                            RoundedRectangle(cornerRadius: 3, style: .continuous)
                                .stroke(HealthV5Colors.scaleTrackBorder, lineWidth: 1)
                        )
                        .frame(width: width, height: 6)
                        .position(x: width / 2, y: centerY)

                    RoundedRectangle(cornerRadius: 2, style: .continuous)
                        .fill(HealthV5Colors.usualRangeFill)
                        .overlay(
                            RoundedRectangle(cornerRadius: 2, style: .continuous)
                                .stroke(HealthV5Colors.usualRangeBorder, lineWidth: 1)
                        )
                        .frame(width: bandW, height: 10)
                        .position(x: lowX + bandW / 2, y: centerY)

                    if let med = usualMedian {
                        let medX = width * CGFloat((Double(med) - domainMin) / totalSpan)
                        Rectangle()
                            .fill(HealthV5Colors.usualMidpoint.opacity(0.75))
                            .frame(width: 1.2, height: 12)
                            .position(x: min(max(medX, 2), width - 2), y: centerY)
                    }

                    if let value {
                        let valX = width * CGFloat((Double(value) - domainMin) / totalSpan)
                        RoundedRectangle(cornerRadius: 1.5, style: .continuous)
                            .fill(tint)
                            .frame(width: 4, height: 14)
                            .position(x: min(max(valX, 3), width - 3), y: centerY)
                    }
                }
            }
            .frame(height: 16)
            .accessibilityHidden(true)
        }
    }
}

/// Raw linear daily activity load bar (lifting + cardio + steps) with optional 7-day avg marker.
/// Never caps or rescales load into 0-21.
struct HealthV5ActivityLoadBar: View {
    let load: HealthV5ActivityLoad

    var body: some View {
        let total = load.totalLoad ?? 0
        let avg = load.sevenDayAverage
        let scaleMax = max(total, avg ?? 0, 10) * 1.18

        VStack(alignment: .leading, spacing: 4) {
            if let avg, load.totalLoad != nil {
                GeometryReader { geo in
                    let markerX = min(max(geo.size.width * CGFloat(avg / scaleMax), 36), max(geo.size.width - 36, 36))
                    Text("7-day avg \(String(format: "%.1f", avg))")
                        .font(.caption2.weight(.semibold).monospacedDigit())
                        .foregroundStyle(HealthV5Colors.secondary)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                        .position(x: markerX, y: 8)
                }
                .frame(height: 16)
            }

            GeometryReader { geo in
                let width = max(geo.size.width, 1)
                let liftingW = width * CGFloat(load.liftingLoad / scaleMax)
                let cardioW = width * CGFloat(load.cardioLoad / scaleMax)
                let stepsW = width * CGFloat((load.stepsLoad ?? 0) / scaleMax)

                ZStack(alignment: .leading) {
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(HealthV5Colors.loadTrack)
                        .frame(width: width, height: 10)

                    if load.totalLoad != nil {
                        HStack(spacing: 2) {
                            if liftingW > 0 {
                                RoundedRectangle(cornerRadius: 3, style: .continuous)
                                    .fill(HealthV5Colors.loadLifting)
                                    .frame(width: max(3, liftingW), height: 10)
                            }
                            if cardioW > 0 {
                                RoundedRectangle(cornerRadius: 3, style: .continuous)
                                    .fill(HealthV5Colors.loadCardio)
                                    .frame(width: max(3, cardioW), height: 10)
                            }
                            if stepsW > 0 {
                                RoundedRectangle(cornerRadius: 3, style: .continuous)
                                    .fill(HealthV5Colors.loadSteps)
                                    .frame(width: max(3, stepsW), height: 10)
                            }
                        }
                    }

                    if let avg, load.totalLoad != nil {
                        let markerX = min(max(width * CGFloat(avg / scaleMax), 2), width - 2)
                        Rectangle()
                            .fill(HealthV5Colors.loadAverageMarker)
                            .frame(width: 2, height: 18)
                            .position(x: markerX, y: 5)
                    }
                }
            }
            .frame(height: 16)
        }
        .accessibilityHidden(true)
    }
}

/// Pure SwiftUI Clarity Trend chart with optional vault-supplied usual range band,
/// 28-day median baseline line, and goal line. Never invents baselines when nil.
struct HealthV5TrendChart: View {
    let series: HealthV5TrendSeries
    let tint: Color
    var goalLineValue: Double? = nil
    var goalLineLabel: String? = nil

    var body: some View {
        let numericValues = series.points.compactMap(\.value)
        if numericValues.isEmpty {
            Text("No readings in this window")
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 12)
        } else {
            let allCandidates: [Double] = numericValues
                + [series.usualRange?.lowerBound, series.usualRange?.upperBound, series.usualMedian, goalLineValue].compactMap { $0 }
            let minVal = (allCandidates.min() ?? 0)
            let maxVal = (allCandidates.max() ?? 100)
            let pad = max((maxVal - minVal) * 0.16, 1.0)
            let lowBound = minVal - pad
            let highBound = maxVal + pad
            let span = max(highBound - lowBound, 1.0)

            VStack(alignment: .leading, spacing: 6) {
                GeometryReader { geo in
                    chartLayer(size: geo.size, lowBound: lowBound, span: span)
                }
                .frame(height: 86)

                HStack {
                    Text(series.points.first?.label ?? "")
                    Spacer()
                    if let goalLineLabel {
                        Text(goalLineLabel)
                            .foregroundStyle(HealthV5Colors.accent)
                        Spacer()
                    }
                    Text(series.points.last?.label ?? "")
                }
                .font(.caption2.monospacedDigit())
                .foregroundStyle(HealthV5Colors.secondary)
            }
            .accessibilityHidden(true)
        }
    }

    private func xPos(index: Int, width: CGFloat) -> CGFloat {
        let count = max(series.points.count, 1)
        guard count > 1 else { return width / 2 }
        return CGFloat(index) / CGFloat(count - 1) * (width - 12) + 6
    }

    private func yPos(value: Double, height: CGFloat, lowBound: Double, span: Double) -> CGFloat {
        let norm = (value - lowBound) / span
        return height - CGFloat(norm) * (height - 12) - 6
    }

    private func chartLayer(size: CGSize, lowBound: Double, span: Double) -> some View {
        let w = max(size.width, 1)
        let h = max(size.height, 1)
        let lastIndex = series.points.count - 1

        return ZStack(alignment: .topLeading) {
            if let range = series.usualRange {
                let topY = yPos(value: range.upperBound, height: h, lowBound: lowBound, span: span)
                let bottomY = yPos(value: range.lowerBound, height: h, lowBound: lowBound, span: span)
                Rectangle()
                    .fill(HealthV5Colors.usualRangeFill)
                    .overlay(
                        Rectangle()
                            .stroke(HealthV5Colors.usualRangeBorder, lineWidth: 0.8)
                    )
                    .frame(width: w, height: max(4, bottomY - topY))
                    .offset(y: topY)
            }

            if let median = series.usualMedian {
                let my = yPos(value: median, height: h, lowBound: lowBound, span: span)
                Path { path in
                    path.move(to: CGPoint(x: 0, y: my))
                    path.addLine(to: CGPoint(x: w, y: my))
                }
                .stroke(
                    HealthV5Colors.usualMidpoint.opacity(0.75),
                    style: StrokeStyle(lineWidth: 1.2, dash: [4, 3])
                )
            }

            if let goalVal = goalLineValue {
                let gy = yPos(value: goalVal, height: h, lowBound: lowBound, span: span)
                Path { path in
                    path.move(to: CGPoint(x: 0, y: gy))
                    path.addLine(to: CGPoint(x: w, y: gy))
                }
                .stroke(
                    HealthV5Colors.accent.opacity(0.75),
                    style: StrokeStyle(lineWidth: 1.2, dash: [4, 3])
                )
            }

            Path { path in
                var started = false
                for index in series.points.indices {
                    guard let v = series.points[index].value else {
                        started = false
                        continue
                    }
                    let p = CGPoint(
                        x: xPos(index: index, width: w),
                        y: yPos(value: v, height: h, lowBound: lowBound, span: span)
                    )
                    if !started {
                        path.move(to: p)
                        started = true
                    } else {
                        path.addLine(to: p)
                    }
                }
            }
            .stroke(tint, style: StrokeStyle(lineWidth: 2.2, lineCap: .round, lineJoin: .round))

            ForEach(Array(series.points.indices), id: \.self) { index in
                if let v = series.points[index].value, series.points.count <= 14 || index == lastIndex {
                    let isLast = index == lastIndex
                    Circle()
                        .fill(isLast ? tint : HealthV5Colors.surface)
                        .overlay(Circle().stroke(tint, lineWidth: 1.8))
                        .frame(width: isLast ? 8 : 5.5, height: isLast ? 8 : 5.5)
                        .position(
                            x: xPos(index: index, width: w),
                            y: yPos(value: v, height: h, lowBound: lowBound, span: span)
                        )
                }
            }
        }
    }
}

// MARK: - Local <180ms Why? Explanation Sheet

struct HealthWhySheet: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dismiss) private var dismiss

    let metric: HealthV5Metric
    var onOpenDetail: ((HealthV5DetailRoute) -> Void)? = nil

    private var snapshot: HealthV5Snapshot { healthV5.snapshot }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(sheetTitle)
                            .font(.title3.weight(.bold).monospacedDigit())
                            .foregroundStyle(HealthV5Colors.text)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("healthv5.why.title")
                        Text(sheetSubtitle)
                            .font(.subheadline)
                            .foregroundStyle(HealthV5Colors.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }

                    HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.surface) {
                        VStack(alignment: .leading, spacing: 10) {
                            ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                                if index > 0 {
                                    Rule()
                                }
                                HealthV5AdaptiveRow(spacing: 8) {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(row.label)
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(HealthV5Colors.text)
                                        if let note = row.note, !note.isEmpty {
                                            Text(note)
                                                .font(.caption)
                                                .foregroundStyle(HealthV5Colors.secondary)
                                                .fixedSize(horizontal: false, vertical: true)
                                        }
                                    }
                                } trailing: {
                                    Text(row.value)
                                        .font(.subheadline.weight(.bold).monospacedDigit())
                                        .foregroundStyle(row.value == "—" ? HealthV5Colors.control : HealthV5Colors.text)
                                }
                            }
                        }
                    }

                    Text(footnote)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                        .fixedSize(horizontal: false, vertical: true)

                    Text("Computed locally · \(HealthV5Copy.notMedicalAdvice)")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)

                    HealthV5AdaptiveRow(spacing: 12) {
                        if let detailRoute = targetDetailRoute, let onOpenDetail {
                            Button {
                                dismiss()
                                onOpenDetail(detailRoute)
                            } label: {
                                HStack(spacing: 4) {
                                    Text(detailLinkLabel)
                                    Image(systemName: "chevron.right")
                                        .font(.caption.weight(.semibold))
                                }
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(HealthV5Colors.accent)
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("healthv5.why.openDetail")
                        }
                    } trailing: {
                        HealthV5CompactActionButton(title: "Done", emphasis: .primary) {
                            dismiss()
                        }
                        .accessibilityIdentifier("healthv5.why.done")
                    }
                    .padding(.top, 4)
                }
                .padding(.horizontal, 18)
                .padding(.top, 12)
                .padding(.bottom, 24)
            }
            .background(HealthV5Colors.canvas.ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                        .foregroundStyle(HealthV5Colors.accent)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private struct ComparisonRow {
        let label: String
        let value: String
        let note: String?
    }

    private var sheetTitle: String {
        switch metric {
        case .readiness:
            if let score = snapshot.readiness.effectiveScore {
                return "Readiness \(score)"
            }
            return HealthV5Copy.whyNoScoreYet
        case .sleep:
            let dur = snapshot.primarySleepSelection?.primary.formattedAsleep ?? "—"
            return "Sleep · \(dur)"
        case .hrv:
            let primary = snapshot.separatedHRV.sdnn.first ?? snapshot.hrvSeries.first
            let reading = primary?.todayMs.map { "\($0) ms" } ?? "—"
            return "Heartbeat spacing (HRV) · \(reading)"
        case .rhr:
            let reading = snapshot.rhr.todayBpm.map { "\($0) bpm" } ?? "—"
            return "Resting heart rate · \(reading)"
        case .activityLoad:
            return "Daily activity load · \(snapshot.activityLoad.formattedTotalLoad)"
        }
    }

    private var sheetSubtitle: String {
        switch metric {
        case .readiness:
            if let score = snapshot.readiness.effectiveScore {
                if let summary = snapshot.readiness.reasonSummary, !summary.isEmpty {
                    return summary
                }
                if let median = snapshot.readiness.usualMedian {
                    let delta = score - median
                    return delta >= 0
                        ? "+\(delta) above your usual \(median)."
                        : "\(delta) below your usual \(median)."
                }
                return "Compared against your 28-day median baseline."
            }
            if snapshot.readinessBand == .building {
                return "\(snapshot.readiness.nightsProgressText) recorded. \(HealthV5Copy.firstWeekExplainer)"
            }
            return snapshot.readiness.missingReasonsText
                ?? snapshot.readiness.reasonSummary
                ?? "Needs all 3 overnight readings and at least 7 nights."
        case .sleep:
            return "Compared with your \(snapshot.bedtime.sleepGoal.formattedHours) global sleep goal."
        case .hrv:
            return "Variation in time between heartbeats while asleep, in milliseconds (ms)."
        case .rhr:
            return "Overnight resting pulse, in beats per minute (bpm)."
        case .activityLoad:
            return "Raw formula: (Active min × workout effort ÷ 5) + (Steps ÷ 1,000)."
        }
    }

    private var rows: [ComparisonRow] {
        switch metric {
        case .readiness:
            let sdnn = snapshot.separatedHRV.sdnn.first
            let hrvVal = sdnn?.todayMs.map { "\($0) ms" } ?? "—"
            let hrvNote = sdnn?.usualMedianMs.map { "Usual \($0) ms" }
                ?? (snapshot.readinessBand == .building ? "Building 7-night baseline" : "No baseline yet")
            let rhrVal = snapshot.rhr.todayBpm.map { "\($0) bpm" } ?? "—"
            let rhrNote = snapshot.rhr.usualMedianBpm.map { "Usual \($0) bpm" }
                ?? (snapshot.readinessBand == .building ? "Building 7-night baseline" : "No baseline yet")
            let sleepVal = snapshot.primarySleepSelection?.primary.formattedAsleep ?? "—"
            let sleepNote = "Goal \(snapshot.bedtime.sleepGoal.formattedHours)"
            return [
                ComparisonRow(label: "Heartbeat spacing (40%)", value: hrvVal, note: hrvNote),
                ComparisonRow(label: "Resting heart rate (30%)", value: rhrVal, note: rhrNote),
                ComparisonRow(label: "Main sleep (30%)", value: sleepVal, note: sleepNote)
            ]

        case .sleep:
            let selection = snapshot.primarySleepSelection
            let bedtimeText = HealthV5BedtimeFormatter.targetBedtimeText(
                bedtime: snapshot.bedtime,
                primarySleep: selection?.primary
            )
            var result: [ComparisonRow] = [
                ComparisonRow(
                    label: "Sleep source used",
                    value: selection?.primary.deviceName ?? "—",
                    note: selection.map { $0.primary.hasDetailedStages ? "Detailed sleep stages" : "Duration recorded" }
                        ?? snapshot.sleepUnavailableReason
                ),
                ComparisonRow(
                    label: "Main sleep",
                    value: selection?.primary.formattedAsleep ?? "—",
                    note: "Goal \(snapshot.bedtime.sleepGoal.formattedHours)"
                )
            ]
            if let alternate = selection?.alternates.first {
                result.append(
                    ComparisonRow(
                        label: "Other recording saved",
                        value: alternate.deviceName,
                        note: "\(alternate.formattedAsleep) · \(alternate.hasDetailedStages ? "Detailed stages" : "Duration only")"
                    )
                )
            }
            result.append(
                ComparisonRow(
                    label: "Target bedtime",
                    value: bedtimeText,
                    note: snapshot.bedtime.wakeTimeText.map { "Wake \($0) − \(snapshot.bedtime.sleepGoal.formattedHours)" }
                        ?? snapshot.bedtime.unavailableReason
                )
            )
            return result

        case .hrv:
            let separated = snapshot.separatedHRV
            var result: [ComparisonRow] = []
            for series in separated.sdnn {
                result.append(
                    ComparisonRow(
                        label: "\(series.deviceName) (SDNN)",
                        value: series.todayMs.map { "\($0) ms" } ?? "—",
                        note: series.usualMedianMs.map { "Usual \($0) ms" } ?? series.unavailableReason ?? "No baseline yet"
                    )
                )
            }
            for series in separated.rmssd {
                result.append(
                    ComparisonRow(
                        label: "\(series.deviceName) (RMSSD)",
                        value: series.todayMs.map { "\($0) ms" } ?? "—",
                        note: series.usualMedianMs.map { "Usual \($0) ms (separate)" } ?? series.unavailableReason ?? "Kept separate"
                    )
                )
            }
            if result.isEmpty {
                result.append(ComparisonRow(label: "Heartbeat spacing", value: "—", note: HealthV5Copy.noReadingLastNight))
            }
            return result

        case .rhr:
            return [
                ComparisonRow(
                    label: "Overnight RHR",
                    value: snapshot.rhr.todayBpm.map { "\($0) bpm" } ?? "—",
                    note: snapshot.rhr.usualMedianBpm.map { "Usual \($0) bpm" }
                        ?? snapshot.rhr.unavailableReason
                        ?? "No baseline yet"
                ),
                ComparisonRow(
                    label: "Readiness weight",
                    value: "30%",
                    note: "Lower overnight pulse usually signals better recovery"
                )
            ]

        case .activityLoad:
            var result: [ComparisonRow] = snapshot.activityLoad.workouts.map { item in
                let loadStr = item.load.map { String(format: "+%.1f", $0) } ?? "—"
                let calc = item.activeMinutes.map { "\($0) min × \(item.effectiveEffort) ÷ 5" } ?? "Duration unavailable"
                return ComparisonRow(label: item.title, value: loadStr, note: calc)
            }
            if let steps = snapshot.activityLoad.steps, let stepsLoad = snapshot.activityLoad.stepsLoad {
                result.append(
                    ComparisonRow(
                        label: "Daily steps",
                        value: String(format: "+%.1f", stepsLoad),
                        note: "\(steps.formatted()) ÷ 1,000"
                    )
                )
            }
            result.append(
                ComparisonRow(
                    label: "Daily activity load",
                    value: snapshot.activityLoad.formattedTotalLoad,
                    note: snapshot.activityLoad.sevenDayAverage.map { String(format: "7-day avg %.1f", $0) }
                        ?? snapshot.activityLoad.unavailableReason
                )
            )
            return result
        }
    }

    private var footnote: String {
        switch metric {
        case .readiness:
            return "Usual values use your 28-day median (requires all 3 inputs and at least 7 nights; no partial scoring). SDNN and RMSSD series stay strictly separate."
        case .sleep:
            return "When two devices record overnight sleep, Hearth Fit uses the recording with detailed sleep stages and keeps the other safely saved. Daytime naps stay separate."
        case .hrv:
            return "SDNN and RMSSD use different formulas and are never merged into one series or baseline."
        case .rhr:
            return "Combined with HRV and sleep when all 3 overnight inputs and at least 7 nights are present."
        case .activityLoad:
            return "Daily activity load is your raw additive day total (never capped at 0–21). Workout effort rating (1–10) is separate and defaults to 5/10 until rated."
        }
    }

    private var targetDetailRoute: HealthV5DetailRoute? {
        switch metric {
        case .readiness: .readiness
        case .sleep: .sleep
        case .hrv, .rhr: .vitals
        case .activityLoad: .activityLoad
        }
    }

    private var detailLinkLabel: String {
        switch metric {
        case .readiness: "Open Readiness in Health"
        case .sleep: "Open Sleep in Health"
        case .hrv, .rhr: "Open Heart history in Health"
        case .activityLoad: "Open Activity load in Health"
        }
    }
}

// MARK: - Workout Effort Rating Sheet (1-10)

struct HealthV5EffortRatingSheet: View {
    @Environment(HealthV5Store.self) private var healthV5
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    let workoutID: String
    @State private var draftRating: Int = 5

    private var item: HealthV5WorkoutEffortItem? {
        healthV5.snapshot.activityLoad.workouts.first { $0.id == workoutID }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                if let item {
                    let duration = item.activeMinutes ?? 0
                    let previewWorkoutLoad = Double(duration) * Double(draftRating) / 5.0
                    let otherWorkoutsLoad = healthV5.snapshot.activityLoad.workouts
                        .filter { $0.id != item.id }
                        .compactMap(\.load)
                        .reduce(0, +)
                    let stepsLoad = healthV5.snapshot.activityLoad.stepsLoad ?? 0
                    let previewDailyTotal = ((previewWorkoutLoad + otherWorkoutsLoad + stepsLoad) * 10).rounded() / 10
                    let columns = Array(
                        repeating: GridItem(.flexible(), spacing: 8),
                        count: dynamicTypeSize.isAccessibilitySize ? 2 : 5
                    )

                    VStack(alignment: .leading, spacing: 14) {
                        HealthV5AdaptiveRow(spacing: 8) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Workout effort rating (1–10)")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(HealthV5Colors.secondary)
                                Text(item.title)
                                    .font(.title3.weight(.bold))
                                    .foregroundStyle(HealthV5Colors.text)
                                if !item.detailSummary.isEmpty {
                                    Text("\(duration) min active · \(item.detailSummary)")
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(HealthV5Colors.secondary)
                                }
                            }
                        } trailing: {
                            HealthV5EffortBadge(text: "\(draftRating)/10", isDefault: draftRating == 5 && item.isDefaultEffort)
                        }

                        LazyVGrid(columns: columns, spacing: 8) {
                            ForEach(1...10, id: \.self) { value in
                                Button {
                                    draftRating = value
                                } label: {
                                    Text("\(value)")
                                        .font(.callout.weight(.bold).monospacedDigit())
                                        .foregroundStyle(draftRating == value ? HealthV5Colors.onAccent : HealthV5Colors.text)
                                        .frame(maxWidth: .infinity, minHeight: 44)
                                        .background(
                                            draftRating == value ? HealthV5Colors.accent : HealthV5Colors.raised,
                                            in: Plate(cut: 6)
                                        )
                                        .overlay(
                                            Plate(cut: 6)
                                                .stroke(
                                                    draftRating == value ? HealthV5Colors.accent : HealthV5Colors.separator,
                                                    lineWidth: 1
                                                )
                                        )
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("healthv5.effortSheet.rating.\(value)")
                                .accessibilityAddTraits(draftRating == value ? .isSelected : [])
                            }
                        }

                        HealthV5ChamferCard(borderColor: HealthV5Colors.separator, background: HealthV5Colors.raised, padding: 12) {
                            VStack(alignment: .leading, spacing: 4) {
                                HealthV5AdaptiveRow(spacing: 8) {
                                    Text("\(draftRating)/10 · \(HealthV5EffortCopy.label(for: draftRating))")
                                        .font(.subheadline.weight(.semibold).monospacedDigit())
                                        .foregroundStyle(HealthV5Colors.text)
                                } trailing: {
                                    Text(String(format: "+%.1f load", previewWorkoutLoad))
                                        .font(.subheadline.weight(.bold).monospacedDigit())
                                        .foregroundStyle(HealthV5Colors.accent)
                                }
                                Text("\(duration) min × \(draftRating) ÷ 5 = +\(String(format: "%.1f", previewWorkoutLoad)) · New daily activity load: \(String(format: "%.1f", previewDailyTotal))")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.secondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }

                        HealthV5AdaptiveRow(spacing: 12) {
                            Button("Reset default (5/10)") {
                                draftRating = 5
                            }
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                            .buttonStyle(.plain)
                        } trailing: {
                            HealthV5CompactActionButton(title: "Save rating (\(draftRating)/10)", emphasis: .primary) {
                                healthV5.setEffortRating(draftRating, for: item.id)
                                dismiss()
                            }
                            .accessibilityIdentifier("healthv5.effortSheet.save")
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.top, 12)
                    .padding(.bottom, 24)
                }
            }
            .background(HealthV5Colors.canvas.ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Close") { dismiss() }
                        .foregroundStyle(HealthV5Colors.accent)
                }
            }
            .onAppear {
                if let item {
                    draftRating = item.effectiveEffort
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}

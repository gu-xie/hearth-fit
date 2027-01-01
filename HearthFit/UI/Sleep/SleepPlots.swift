import SwiftUI

extension HealthV5Colors {
    static let sleepHeart = Color(uiColor: UIColor { traits in
        ThemeRGBA(hex: traits.userInterfaceStyle == .dark ? 0xFF92A1 : 0xA8243A).uiColor
    })
}

extension SleepNight {
    static func color(_ key: String) -> Color {
        switch key {
        case "awake": SleepColor.sleepAwake
        case "rem": SleepColor.sleepRem
        case "core", "light": SleepColor.sleepCore
        case "deep": SleepColor.sleepDeep
        case "unspecified": SleepColor.control
        default: SleepColor.secondary
        }
    }
}

struct SleepPlot: View {
    let night: SleepNight
    @Binding var cursor: Double
    let heart: Bool
    @GestureState private var horizontalDrag: Bool?
    @Environment(\.dynamicTypeSize) private var size
    @ScaledMetric(relativeTo: .caption2) private var row: CGFloat = 27
    private var rate: SleepVital? { night.vitals?.readings["heart_rate"] }
    private var time: String { night.clock(at: night.time(cursor)) }
    private var reading: String { night.pulse(at: cursor).map { "\(Int($0.rounded())) bpm" } ?? "—" }
    private var detail: String {
        guard let s = night.segment(at: cursor) else { return "No data" }
        return "\(s.label) · \(night.clock(at: s.startMs))–\(night.clock(at: s.endMs)) (\(SleepText.duration(s.endMs - s.startMs)))"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack(alignment: .top, spacing: 6) {
                if !size.isAccessibilitySize {
                    VStack(alignment: .trailing, spacing: 0) {
                        ForEach(night.stages, id: \.self) { stage in
                            Text(stage == "unspecified" ? "Asleep*" : SleepNight.Segment.label(stage))
                                .font(.caption2.weight(.medium)).frame(height: row)
                        }
                    }.foregroundStyle(SleepColor.secondary)
                        .frame(height: heart ? 102 : row * CGFloat(night.stages.count))
                        .opacity(heart ? 0 : 1)
                        .overlay {
                            if heart, let low = rate?.minimum, let high = rate?.maximum {
                                VStack {
                                    Text("\(Int(high.rounded()))")
                                    Spacer()
                                    Text("\(Int(low.rounded()))")
                                }.font(.caption2).foregroundStyle(SleepColor.secondary)
                            }
                        }
                }
                VStack(spacing: 5) {
                    plot
                    HStack {
                        Text(SleepText.clock(night.startMinute))
                        Spacer()
                        if !size.isAccessibilitySize { Text(night.clock(at: night.time(0.5))); Spacer() }
                        Text(SleepText.clock(night.endMinute))
                    }.font(.caption2.monospaced()).foregroundStyle(SleepColor.secondary)
                }
            }.accessibilityHidden(true)
            if size.isAccessibilitySize && !heart {
                ForEach(night.stages, id: \.self) { key in
                    Label(SleepNight.Segment.label(key), systemImage: "square.fill").foregroundStyle(SleepNight.color(key))
                }
            }
            if !heart && night.totals["unspecified"] != nil { Text("* Asleep (unspecified)").font(.caption) }
            if !heart {
                Slider(value: $cursor, in: 0...1)
                    .accessibilityLabel("Sleep timeline")
                    .accessibilityValue("\(time) · \(detail) · \(reading)")
                    .accessibilityAdjustableAction { direction in
                        step(direction == .increment ? 1 : -1)
                    }
                    .accessibilityIdentifier("sleep.cursor")
            }
            HealthV5AdaptiveRow(spacing: 3) {
                Text(heart ? time : "\(time) · \(detail)").font(.caption.bold()).fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier(heart ? "sleep.pulse.time" : "sleep.stage")
            } trailing: {
                Text(reading).font(.caption.monospaced().bold()).foregroundStyle(SleepColor.sleepHeart)
            }
            .padding(8).background(SleepColor.raised, in: RoundedRectangle(cornerRadius: 9))
            .accessibilityElement(children: .combine)
            .accessibilityLabel("\(time) · \(detail) · \(reading)")
            .accessibilityAdjustableAction { step($0 == .increment ? 1 : -1) }
            .accessibilityIdentifier(heart ? "sleep.heartValue" : "sleep.inspection")
        }
    }

    private func step(_ delta: Int) {
        guard let segment = night.segment(at: cursor), let i = night.timeline.firstIndex(of: segment),
              night.timeline.indices.contains(i + delta) else { return }
        let target = night.timeline[i + delta]
        cursor = night.fraction(target.startMs + (target.endMs - target.startMs) / 2)
    }

    private var plot: some View {
        GeometryReader { proxy in
            Canvas { context, bounds in
                if heart { drawHeart(context: &context, size: bounds) }
                else { drawStages(context: &context, size: bounds) }
                let x = bounds.width * cursor
                var line = Path()
                line.move(to: CGPoint(x: x, y: 0))
                line.addLine(to: CGPoint(x: x, y: bounds.height))
                context.stroke(line, with: .color(SleepColor.text), style: StrokeStyle(lineWidth: 1.5, dash: [3, 2]))
            }
            .contentShape(Rectangle())
            .onTapGesture { point in
                cursor = min(1, max(0, point.x / max(1, proxy.size.width)))
            }
            // Give the scroll view first chance at vertical pans. Lock direction
            // in screen coordinates so movement of the plot cannot change it.
            .simultaneousGesture(
                DragGesture(minimumDistance: 24, coordinateSpace: .global)
                    .updating($horizontalDrag) { event, horizontal, _ in
                        if horizontal == nil {
                            horizontal = abs(event.translation.width) > abs(event.translation.height)
                        }
                    }
                    .onChanged { event in
                        guard horizontalDrag == true else { return }
                        let x = event.location.x - proxy.frame(in: .global).minX
                        cursor = min(1, max(0, x / max(1, proxy.size.width)))
                    }
            )
        }.frame(height: heart ? 102 : row * CGFloat(night.stages.count))
    }

    private func drawStages(context: inout GraphicsContext, size: CGSize) {
        let keys = night.stages
        for i in keys.indices {
            let track = CGRect(x: 0, y: CGFloat(i) * row + 2, width: size.width, height: row - 4)
            context.fill(Path(roundedRect: track, cornerRadius: 5), with: .color(SleepColor.raised.opacity(0.7)))
        }
        var previous: CGPoint?
        for s in night.timeline {
            guard let i = keys.firstIndex(of: s.stage) else { continue }
            let x = night.fraction(s.startMs) * size.width
            let end = night.fraction(s.endMs) * size.width
            let y = (CGFloat(i) + 0.5) * row
            if let previous {
                var connector = Path()
                connector.move(to: previous)
                connector.addLine(to: CGPoint(x: x, y: y))
                context.stroke(connector, with: .color(SleepColor.control.opacity(0.6)))
            }
            previous = CGPoint(x: end, y: y)
            let rect = CGRect(x: x, y: y - row * 0.34, width: max(1, end - x), height: row * 0.68)
            let bar = Path(roundedRect: rect, cornerRadius: min(4, rect.width / 2))
            if s.stage == "unknown" {
                context.drawLayer { layer in
                    layer.clip(to: bar)
                    for dx in stride(from: rect.minX - row, through: rect.maxX, by: 5) {
                        var hatch = Path()
                        hatch.move(to: CGPoint(x: dx, y: rect.maxY))
                        hatch.addLine(to: CGPoint(x: dx + row, y: rect.minY))
                        layer.stroke(hatch, with: .color(SleepColor.secondary))
                    }
                }
            } else {
                context.fill(bar, with: .color(SleepNight.color(s.stage)))
            }
            if s.startMs <= night.time(cursor) && night.time(cursor) < s.endMs {
                context.stroke(bar, with: .color(SleepColor.text), lineWidth: 1.5)
            }
        }
    }

    private func drawHeart(context: inout GraphicsContext, size: CGSize) {
        guard let rate, let series = rate.series, let low = rate.minimum, let high = rate.maximum else { return }
        var line = Path()
        let inset: CGFloat = 7
        for (i, sample) in series.enumerated() {
            let x = night.fraction(sample.startMs) * size.width
            let y = inset + (size.height - inset * 2) * (high - sample.mean) / max(1, high - low)
            let point = CGPoint(x: x, y: y)
            if i == 0 || sample.breakBefore || sample.startMs - series[i - 1].startMs > 900_000 {
                line.move(to: point)
            } else { line.addLine(to: point) }
            let active = (sample.startMs..<(sample.startMs + 300_000)).contains(night.time(cursor))
            let radius: CGFloat = active ? 4 : 1.1
            context.fill(Path(ellipseIn: CGRect(x: x - radius, y: y - radius, width: radius * 2, height: radius * 2)),
                         with: .color(SleepColor.sleepHeart))
        }
        context.stroke(line, with: .color(SleepColor.sleepHeart), lineWidth: 2)
    }
}

struct SleepStages: View {
    let night: SleepNight
    var body: some View {
        SleepCard {
            HealthV5AdaptiveRow {
                Text("Stages").font(.headline)
            } trailing: {
                Text("% of asleep time").font(.caption).foregroundStyle(SleepColor.secondary)
            }
            ForEach(night.stages, id: \.self) { key in
                let percent = night.percentages[key]
                VStack(spacing: 4) {
                    HealthV5AdaptiveRow {
                        SleepStageLabel(key: key)
                    } trailing: {
                        HStack {
                            Text(SleepText.duration(night.totals[key])).bold().accessibilityIdentifier("sleep.total.\(key)")
                            if key == "awake" { Text("Separate").font(.caption) }
                            else if key != "unknown" {
                                Text(percent.map { "\(Int($0.rounded()))%" } ?? "—").foregroundStyle(SleepColor.secondary)
                            }
                        }
                    }
                    if let percent {
                        GeometryReader { proxy in
                            Capsule().fill(SleepNight.color(key)).frame(width: proxy.size.width * percent / 100)
                        }.frame(height: 3)
                    }
                }.padding(8).background(SleepColor.raised, in: RoundedRectangle(cornerRadius: 9))
            }
        }
    }
}

private struct SleepStageLabel: View {
    let key: String
    var body: some View {
        HStack(spacing: 5) {
            RoundedRectangle(cornerRadius: 2).fill(SleepNight.color(key)).frame(width: 9, height: 9)
            Text(SleepNight.Segment.label(key)).font(.footnote.bold())
        }
    }
}

struct SleepComparisonLens: View {
    let night: SleepNight
    private var keys: [String] { night.stages.filter { $0 != "unknown" } }
    private var scale: Double {
        let longest = keys.map { max(Double(night.totals[$0] ?? 0), night.comparisons[$0 + "_ms"]?.average ?? 0) }.max() ?? 0
        return max(1, ceil(longest / 3_600_000)) * 3_600_000
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Average asleep · \(SleepText.duration(night.baseline.average.map { Int64($0) }))").font(.headline)
            Text(night.baseline.sampleLabel).accessibilityIdentifier("sleep.count")
            ForEach(keys, id: \.self) { key in
                let stats = night.comparisons[key + "_ms"] ?? .empty
                let value = night.totals[key]
                HealthV5AdaptiveRow(spacing: 2) {
                    SleepStageLabel(key: key)
                } trailing: {
                    Text("\(SleepText.duration(value)) · avg \(SleepText.duration(stats.average.map { Int64($0) }))")
                }
                GeometryReader { proxy in
                    let unit = proxy.size.width / scale
                    ZStack(alignment: .leading) {
                        Capsule().fill(SleepColor.raised)
                        if let value { Capsule().fill(SleepNight.color(key)).frame(width: unit * Double(value)) }
                        if let avg = stats.average {
                            Rectangle().fill(SleepColor.text).frame(width: 3, height: 16).offset(x: unit * avg - 1.5)
                        }
                    }
                }.frame(height: 16)
                Text(stats.count < 7 ? stats.sampleLabel : "\(stats.count) nights with this stage")
                    .foregroundStyle(SleepColor.secondary)
            }
            Text("Vertical marks show 30-day averages. Only nights with detailed stages count toward stage averages.")
            if night.differentSourceMajority { Text("Includes more than one recording source") }
        }.font(.caption)
    }
}

struct SleepContinuity: View {
    let night: SleepNight
    var body: some View {
        SleepCard {
            Text("Continuity").font(.headline)
            Text("Your usual range · \(night.baseline.sampleLabel)").font(.caption).foregroundStyle(SleepColor.secondary)
                .fixedSize(horizontal: false, vertical: true)
            metric("Awake time", "awake_ms")
            metric("Awakenings", "awakenings")
            metric("Continuity", "continuity_percent")
            Text(night.metric("continuity_percent") == nil ? "Less than 90% of the window has recorded stages" :
                "Asleep ÷ recorded asleep and awake time").font(.caption).foregroundStyle(SleepColor.secondary)
            metric("Efficiency", "efficiency_percent")
            if night.metric("efficiency_percent") == nil {
                Text(night.session.report?.efficiencyReason ?? (night.session.inBedDurationMs == nil ?
                    "Time in bed not recorded" : "Time in bed inconsistent")).font(.caption)
            } else { Text("Time in bed · \(SleepText.duration(night.session.inBedDurationMs))").font(.caption) }
        }
    }

    private func metric(_ label: String, _ key: String) -> some View {
        let value = night.metric(key)
        let stats = night.comparisons[key] ?? .empty
        func display(_ v: Double) -> String {
            if key == "awake_ms" { return SleepText.duration(Int64(v)) }
            return "\(Int(v.rounded()))" + (key == "awakenings" ? "" : "%")
        }
        return VStack(alignment: .leading, spacing: 4) {
            HealthV5AdaptiveRow {
                Text("\(label)  \(value.map(display) ?? "—")").font(.footnote.bold())
            } trailing: {
                if let value, stats.count >= 7, let low = stats.p25, let high = stats.p75 {
                    Text(value < low ? "▼ Below" : value > high ? "▲ Above" : "● Within")
                        .font(.caption.bold()).foregroundStyle((low...high).contains(value) ? SleepColor.success : SleepColor.accent)
                }
            }
            if stats.count >= 7, let low = stats.p25, let high = stats.p75 {
                GeometryReader { proxy in
                    let unit = (proxy.size.width - 10) / max(1, high, value ?? 0)
                    ZStack(alignment: .leading) {
                        Capsule().fill(SleepColor.raised)
                        Capsule().fill(SleepColor.accent.opacity(0.45)).frame(width: max(4, (high - low) * unit)).offset(x: low * unit + 3)
                        if let value { Circle().fill(SleepColor.text).frame(width: 9).offset(x: value * unit) }
                    }
                }.frame(height: 9)
                Text("Your usual range \(display(low))–\(display(high)) · \(stats.count) nights")
                    .font(.caption).fixedSize(horizontal: false, vertical: true)
            } else { Text("— · \(stats.sampleLabel)").font(.caption) }
        }
    }
}

import SwiftUI
import Charts

struct SleepTrends: View {
    let days: [SleepHistory.Day]
    let goal: HealthV5SleepGoal
    @Binding var range: Int
    @Binding var naps: Bool
    let open: (String) -> Void
    private var visible: [SleepHistory.Day] { Array(days.suffix([7, 30, 90][range])) }
    private var nights: [SleepNight] { visible.compactMap(\.night) }
    private var average: Double? { nights.last?.baseline.average }

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 10) {
            SleepPicker(choices: ["7D", "30D", "90D"], index: $range)
            SleepCard {
                HealthV5AdaptiveRow {
                    Text("Duration · \(visible.count) days").font(.headline)
                } trailing: {
                    Text("\(nights.count) of \(visible.count) nights").font(.caption)
                }
                let mean = nights.isEmpty ? nil : nights.reduce(Int64(0)) { $0 + $1.session.asleepDurationMs } / Int64(nights.count)
                Text("Average \(SleepText.duration(mean)) · Goal met \(nights.filter { $0.session.asleepDurationMs >= Int64(goal.minutes * 60_000) }.count) / \(nights.count)")
                Text("30-day average \(SleepText.duration(average.map { Int64($0) })) · \((nights.last?.baseline ?? .empty).sampleLabel)")
                    .font(.caption).foregroundStyle(SleepColor.secondary)
                durationChart
                Text("Main sleep · Dashed goal \(goal.formattedHours) · Solid 30-day average").font(.caption)
                Toggle("Show naps separately", isOn: $naps).tint(SleepColor.sleepRem)
            }
            SleepCard {
                let schedule = SleepSchedule(nights: nights)
                Text("Schedule consistency").font(.headline)
                Text("\(schedule.count) eligible nights · 7 needed").font(.caption)
                HealthV5AdaptiveRow {
                    Text("Bedtime \(variation(schedule.onsetVariationMinutes))")
                } trailing: {
                    Text("Wake \(variation(schedule.wakeVariationMinutes))")
                }
                scheduleChart
                if nights.contains(where: \.changedZone) {
                    Text("TZ · Time-zone changes are excluded from consistency.").font(.caption).foregroundStyle(SleepColor.bedtimeTokenFg)
                }
            }
            Text("Nights").font(.headline)
            ForEach(visible.reversed()) { day in
                Button { open(day.id) } label: {
                    SleepCard {
                        HealthV5AdaptiveRow {
                            Text(SleepText.date(day.id)).bold()
                        } trailing: {
                            Text(day.night.map { SleepText.duration($0.session.asleepDurationMs) } ?? "No data").bold()
                        }
                        if let night = day.night {
                            Text(night.headline).font(.footnote)
                            Text("\(night.source) · \(night.windowLabel)" + (night.changedZone ? " · TZ" : ""))
                                .font(.caption).foregroundStyle(SleepColor.secondary)
                        }
                    }
                }.buttonStyle(.plain).disabled(day.night == nil).accessibilityIdentifier("sleep.trend.\(day.id)")
            }
        }
    }

    private func variation(_ value: Double?) -> String { value.map { "±\(Int($0.rounded())) min" } ?? "—" }

    private var durationChart: some View {
        let entries = visible
        return Chart {
            ForEach(entries) { day in
                if let night = day.night {
                    BarMark(x: .value("Night", day.id), y: .value("Asleep", Double(night.session.asleepDurationMs) / 3_600_000))
                        .foregroundStyle(SleepColor.sleepCore).cornerRadius(3)
                }
                if naps && !day.naps.isEmpty {
                    let hours = Double(day.naps.reduce(Int64(0)) { $0 + $1.session.asleepDurationMs }) / 3_600_000
                    BarMark(x: .value("Night", day.id), y: .value("Naps", hours))
                        .foregroundStyle(SleepColor.sleepRem).cornerRadius(2)
                }
            }
            RuleMark(y: .value("Goal", goal.hours)).lineStyle(StrokeStyle(lineWidth: 1.5, dash: [4, 3]))
                .foregroundStyle(SleepColor.accent)
            if let average {
                RuleMark(y: .value("30-day average", average / 3_600_000)).foregroundStyle(SleepColor.text)
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading) { tick in
                AxisGridLine()
                if let hour = tick.as(Int.self) { AxisValueLabel { Text("\(hour)h") } }
            }
        }
        .modifier(SleepChartAxis(days: entries, open: open))
    }

    private var scheduleChart: some View {
        let entries = visible
        return Chart(entries) { day in
            if let night = day.night {
                let start = night.startMinute >= 720 ? night.startMinute - 1440 : night.startMinute
                let end = night.endMinute < start ? night.endMinute + 1440 : night.endMinute
                BarMark(x: .value("Night", day.id), yStart: .value("Wake", -end), yEnd: .value("Bedtime", -start))
                    .foregroundStyle(night.changedZone ? SleepColor.sleepRem : SleepColor.sleepCore.opacity(0.7))
                    .cornerRadius(3)
                    .accessibilityLabel("\(SleepText.date(day.id)) · \(night.windowLabel)")
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading, values: .stride(by: 240)) { value in
                AxisGridLine()
                if let time = value.as(Int.self) { AxisValueLabel { Text(SleepText.clock(-time)) } }
            }
        }
        .modifier(SleepChartAxis(days: entries, open: open))
    }
}

private struct SleepChartAxis: ViewModifier {
    let days: [SleepHistory.Day]
    let open: (String) -> Void
    func body(content: Content) -> some View {
        VStack {
            content.chartXScale(domain: days.map(\.id)).chartXAxis(.hidden).frame(height: 160)
                .chartOverlay { proxy in
                    GeometryReader { geometry in
                        Rectangle().fill(.clear).contentShape(Rectangle()).onTapGesture { point in
                            guard let frame = proxy.plotFrame,
                                  let key: String = proxy.value(atX: point.x - geometry[frame].minX),
                                  days.contains(where: { $0.id == key && $0.night != nil }) else { return }
                            open(key)
                        }
                    }
                }
            if let first = days.first, let last = days.last {
                HealthV5AdaptiveRow {
                    Text(SleepText.date(first.id))
                } trailing: {
                    Text(SleepText.date(last.id))
                }.font(.caption).foregroundStyle(SleepColor.secondary)
            }
        }
    }
}

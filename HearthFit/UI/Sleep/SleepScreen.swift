import SwiftUI

typealias SleepColor = HealthV5Colors

enum SleepText {
    static func date(_ key: String) -> String {
        guard let date = VaultTrendsDateFormat.parseDay(key, calendar: .current) else { return key }
        return date.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day())
    }
    static func duration(_ ms: Int64?) -> String {
        guard let ms else { return "—" }
        let m = (ms + 30_000) / 60_000
        if m == 0 && ms > 0 { return "<1m" }
        return m < 60 ? "\(m)m" : String(format: "%dh %02dm", Int(m / 60), Int(m % 60))
    }
    static func clock(_ minute: Int) -> String {
        let m = (minute % 1440 + 1440) % 1440
        return String(format: "%d:%02d %@", (m / 60 + 11) % 12 + 1, m % 60, m < 720 ? "AM" : "PM")
    }
    static func offset(_ seconds: Int) -> String {
        String(format: "UTC%@%02d:%02d", seconds < 0 ? "−" : "+", abs(seconds) / 3600, abs(seconds) / 60 % 60)
    }
}

extension SleepNight {
    var windowLabel: String { "\(SleepText.clock(startMinute))–\(SleepText.clock(endMinute))" }
    func clock(at ms: Int64) -> String {
        let date = Date(timeIntervalSince1970: Double(ms) / 1000)
        var offset = ms == session.startMs ? offsets.start : offsets.end
        if changedZone, let name = session.tzName, let zone = TimeZone(identifier: name),
           ms > session.startMs, ms < session.endMs {
            offset = zone.secondsFromGMT(for: date)
        }
        return SleepText.clock(Self.minute(ms, offset: offset))
    }
}

struct SleepCard<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: 8) { content }
            .frame(maxWidth: .infinity, alignment: .leading)
            .fixedSize(horizontal: false, vertical: true)
            .padding(12)
            .background(SleepColor.surface, in: RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(SleepColor.separator))
    }
}

struct SleepPicker: View {
    let choices: [String]
    @Binding var index: Int
    @Environment(\.dynamicTypeSize) private var size
    var body: some View {
        let layout = size.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 2)) : AnyLayout(HStackLayout(spacing: 2))
        layout {
            ForEach(choices.indices, id: \.self) { i in
                Button { index = i } label: {
                    Text(choices[i]).font(.footnote.bold()).frame(maxWidth: .infinity, minHeight: 36)
                        .foregroundStyle(index == i ? SleepColor.text : SleepColor.secondary)
                        .background(index == i ? SleepColor.raised : Color.clear, in: RoundedRectangle(cornerRadius: 8))
                        .overlay(RoundedRectangle(cornerRadius: 8).stroke(index == i ? SleepColor.control : Color.clear))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(index == i ? .isSelected : [])
            }
        }
        .padding(3).background(SleepColor.canvas, in: RoundedRectangle(cornerRadius: 11))
        .overlay(RoundedRectangle(cornerRadius: 11).stroke(SleepColor.separator))
    }
}

struct SleepEntryCard: View {
    let night: SleepNight
    @Environment(HealthV5Store.self) private var health
    var body: some View {
        Button { health.sleepDestination = SleepDestination(origin: "Health") } label: {
            SleepCard {
                HealthV5AdaptiveRow {
                    Label("Sleep · \(SleepText.date(night.date))", systemImage: "moon.fill")
                } trailing: {
                    Image(systemName: "chevron.right").foregroundStyle(SleepColor.accent)
                }
                Text(SleepText.duration(night.session.asleepDurationMs)).font(.title.bold())
                if !night.summarySegments.isEmpty { TodaySegmentBar(segments: night.summarySegments, height: 8) }
                Text("\(night.windowLabel) · \(night.source)").font(.caption).foregroundStyle(SleepColor.secondary)
            }
        }.buttonStyle(.plain).accessibilityIdentifier("healthv5.open.sleep")
    }
}

// The same host sits above both tab layouts, so a hinge change can't reset navigation or inspection.
struct SleepHost: ViewModifier {
    @Environment(HealthV5Store.self) private var health
    @Environment(\.accessibilityReduceMotion) private var reduce
    func body(content: Content) -> some View {
        ZStack {
            content.accessibilityHidden(health.sleepDestination != nil).allowsHitTesting(health.sleepDestination == nil)
            if let route = health.sleepDestination {
                SleepScreen(route: route).transition(.opacity)
            }
        }.animation(reduce ? nil : .easeOut(duration: 0.15), value: health.sleepDestination != nil)
    }
}

struct SleepReportLink: View {
    @Environment(HealthV5Store.self) private var health
    var body: some View {
        Button("Open Sleep") { launch() }.onAppear { launch() }
    }
    private func launch() {
        health.activeHealthDetail = nil
        health.sleepDestination = SleepDestination(origin: "Health")
    }
}

private struct SleepScreen: View {
    @Environment(HealthV5Store.self) private var health
    @Environment(\.dynamicTypeSize) private var size
    let route: SleepDestination
    @State private var selected: String?
    @State private var tab = 0
    @State private var lens = 0
    @State private var cursor: Double?
    @State private var range = 1
    @State private var naps = false
    @State private var sheet: Sheet?
    private enum Sheet: String, Identifiable {
        case source, goal, heart
        var id: String { rawValue }
    }
    init(route: SleepDestination) {
        self.route = route
        _selected = State(initialValue: route.day)
    }
    private var history: SleepHistory { health.sleepHistory }
    private var day: SleepHistory.Day? { history.selected(selected) }
    private var goal: HealthV5SleepGoal { health.snapshot.bedtime.sleepGoal }

    var body: some View {
        GeometryReader { proxy in
            let wide = proxy.size.width >= HealthV5Layout.duoBreakpoint && !size.isAccessibilitySize
            VStack(spacing: 4) {
                controls
                ScrollView {
                    VStack(alignment: .leading, spacing: 10) {
                        if history.offline, let stamp = history.syncedAt {
                            Text("Offline · Cached sleep · Last synced \(stamp.formatted(date: .abbreviated, time: .shortened))")
                        }
                        if history.legacy { Text("Update the vault to see the full sleep report") }
                        if tab == 1 {
                            SleepTrends(days: history.days, goal: goal, range: $range, naps: $naps, open: open)
                        } else if let night = day?.night {
                            let binding = Binding(get: { cursor ?? night.initialCursor }, set: { cursor = $0 })
                            if wide {
                                HStack(alignment: .top, spacing: 12) {
                                    primary(night, binding)
                                        .frame(width: (proxy.size.width - 48) * 0.51)
                                    Divider()
                                    secondary(night, binding)
                                }
                            } else {
                                primary(night, binding)
                                secondary(night, binding)
                            }
                        } else {
                            SleepCard {
                                Text("No overnight sleep recorded").font(.headline).accessibilityIdentifier("sleep.headline")
                                Text("Time asleep — · Sleep goal —")
                            }
                            otherSleep(history.days.flatMap(\.naps).reversed())
                        }
                    }.padding(.horizontal, 11).padding(.vertical, 6).padding(.bottom, 32)
                }.id(tab)
            }
        }
        .font(.subheadline).monospacedDigit()
        .foregroundStyle(SleepColor.text).tint(SleepColor.accent)
        .background(SleepColor.canvas.ignoresSafeArea())
        .onChange(of: day?.id) { _, new in
            cursor = nil
            if selected != nil { selected = new }
        }
        .sheet(item: $sheet) { item in
            switch item {
            case .source:
                if let night = day?.night { sourceSheet(night).presentationDetents([.medium, .large]) }
            case .goal:
                NavigationStack {
                    List {
                        ForEach(HealthV5SleepGoal.allOptions, id: \.minutes) { option in
                            Button {
                                health.setSleepGoal(minutes: option.minutes)
                                sheet = nil
                            } label: {
                                HStack {
                                    Text(option.formattedHours)
                                    Spacer()
                                    if goal == option { Image(systemName: "checkmark") }
                                }
                            }
                        }
                    }.navigationTitle("Sleep goal")
                }
            case .heart:
                HealthVitalsDetailView(wide: false, onOpenWhy: nil, onDismiss: { sheet = nil })
            }
        }
    }

    private var controls: some View {
        HStack(spacing: 6) {
            Button { health.sleepDestination = nil } label: {
                HStack(spacing: 3) {
                    Image(systemName: "chevron.left")
                    if !size.isAccessibilitySize { Text(route.origin) }
                }.frame(minWidth: 44, minHeight: 44)
            }.accessibilityLabel("Back to \(route.origin)").keyboardShortcut(.cancelAction)
            Spacer(minLength: 0)
            SleepPicker(choices: ["Night", "Trends"], index: $tab).frame(maxWidth: 208)
            Spacer(minLength: 0)
            Button { sheet = .goal } label: {
                Image(systemName: "ellipsis.circle").font(.title2).frame(width: 44, height: 44)
            }.accessibilityLabel("Edit sleep goal")
        }.foregroundStyle(SleepColor.accent).padding(.horizontal, 10)
    }

    private func open(_ key: String) {
        selected = key
        cursor = nil
        tab = 0
    }

    private func primary(_ night: SleepNight, _ position: Binding<Double>) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if night.date == history.latest?.date && night.date != history.days.last?.id {
                Text("Last night hasn't synced yet").font(.footnote).foregroundStyle(SleepColor.secondary)
            }
            dateHeader(night)
            SleepCard {
                Label("SLEEP STAGES ARE DEVICE ESTIMATES", systemImage: "circle.fill")
                    .font(.caption2.monospaced().weight(.medium)).foregroundStyle(SleepColor.secondary)
                Text(night.headline).font(.headline.bold()).fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("sleep.headline")
                Divider()
                HealthV5AdaptiveRow(spacing: 2) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(SleepText.duration(night.session.asleepDurationMs)).font(.title2.bold())
                            .accessibilityIdentifier("sleep.duration")
                        Text("asleep · \(goal.formattedHours) goal").font(.caption).foregroundStyle(SleepColor.secondary)
                    }
                } trailing: {
                    HStack {
                        VStack(alignment: .trailing) {
                            Text("Sleep goal").font(.caption.bold())
                            Text("Duration only").font(.caption2).foregroundStyle(SleepColor.secondary)
                        }
                        Text("\(night.goalPercent)").font(.title2.bold()).foregroundStyle(SleepColor.accent)
                            .accessibilityIdentifier("sleep.goal")
                    }.padding(7).background(SleepColor.raised, in: RoundedRectangle(cornerRadius: 11))
                }
                if let mean = night.baseline.average {
                    let delta = Int(((Double(night.session.asleepDurationMs) - mean) / 60_000).rounded())
                    Text("30-day average \(SleepText.duration(Int64(mean))) · \(delta > 0 ? "+" : "")\(delta)m · \(night.baseline.count) nights")
                        .font(.caption).foregroundStyle(SleepColor.secondary)
                }
                if night.session.report?.estimated == true { Text("Estimated from session length") }
                if !night.detailed { Text("Stages not recorded") }
                if night.partial { Text("Partial stage data") }
            }
            SleepCard {
                SleepPicker(choices: ["Timeline", "30-day average"], index: $lens)
                if lens == 0 { SleepPlot(night: night, cursor: position, heart: false) }
                else { SleepComparisonLens(night: night) }
            }
            SleepStages(night: night)
            SleepContinuity(night: night)
        }
    }

    private func dateHeader(_ night: SleepNight) -> some View {
        let dates = history.days.compactMap { $0.night?.date }
        let prior = dates.last { $0 < night.date }
        let next = dates.first { $0 > night.date }
        let extra = night.otherRecordings.count
        let s = night.session
        return VStack(alignment: .leading, spacing: 3) {
            HealthV5AdaptiveRow(spacing: 2) {
                Text(SleepText.date(night.date)).bold().accessibilityIdentifier("sleep.date")
            } trailing: {
                Button { sheet = .source } label: {
                    HStack(spacing: 3) {
                        Text("Recorded by \(night.source)" + (extra > 0 ? " +\(extra)" : ""))
                        Image(systemName: "chevron.down")
                    }.font(.caption.weight(.medium)).padding(7).background(SleepColor.raised, in: RoundedRectangle(cornerRadius: 14))
                }.buttonStyle(.plain).accessibilityIdentifier("sleep.source")
            }
            HStack {
                Button { if let prior { open(prior) } } label: { Image(systemName: "chevron.left").frame(width: 44, height: 36) }
                    .disabled(prior == nil).accessibilityLabel("Previous night")
                Text(night.windowLabel).font(.footnote.monospaced()).frame(maxWidth: .infinity)
                Button { if let next { open(next) } } label: { Image(systemName: "chevron.right").frame(width: 44, height: 36) }
                    .disabled(next == nil).accessibilityLabel("Next night")
            }
            if !(s.startOffsetSupplied ?? ((s.startZoneOffsetSec ?? 0) != 0)) ||
                !(s.endOffsetSupplied ?? ((s.endZoneOffsetSec ?? 0) != 0)) {
                Text("Missing time zone · Using device time where needed").font(.caption)
            }
            if night.changedZone || night.offsets.end != TimeZone.current.secondsFromGMT(for: Date(timeIntervalSince1970: Double(s.endMs) / 1000)) {
                Text("TZ · \(SleepText.offset(night.offsets.start)) → \(SleepText.offset(night.offsets.end)) · \(SleepText.duration(night.window)) elapsed")
                    .font(.caption).foregroundStyle(SleepColor.bedtimeTokenFg)
            }
        }
    }

    private func secondary(_ night: SleepNight, _ position: Binding<Double>) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SleepVitalsCard(night: night, cursor: position, showHeart: { sheet = .heart })
            otherSleep(day?.naps ?? [])
            if night.date == history.latest?.date {
                let today = health.todayHealth(at: health.currentDate)
                SleepCard {
                    Text("Tonight").font(.headline)
                    Text(today.snapshot.bedtime.targetTimeText ?? "–").font(.title2.bold()).foregroundStyle(SleepColor.bedtimeTokenFg)
                    Text(today.snapshot.wakeTimeText.map { "Based on \($0) wake and \(goal.formattedHours) sleep goal" } ?? TodaySleep.missing).font(.caption)
                    Button("Edit sleep goal") { sheet = .goal }.buttonStyle(.bordered)
                }
            }
        }
    }

    @ViewBuilder private func otherSleep(_ items: [SleepNight]) -> some View {
        if !items.isEmpty {
            SleepCard {
                Text("Other sleep and naps").font(.headline)
                ForEach(items, id: \.session.startMs) { nap in
                    DisclosureGroup {
                        Text("\(SleepText.date(nap.date)) · \(nap.source) · Kept separate from the sleep goal")
                        if let gap = nap.splitGap { Text("\(gap / 60_000)m gap") }
                    } label: {
                        VStack(alignment: .leading) {
                            Text(nap.splitGap == nil ? "Other sleep" : "Another sleep period").bold()
                            Text("\(nap.windowLabel) · \(SleepText.duration(nap.session.asleepDurationMs))").font(.caption)
                        }
                    }
                }
            }
        }
    }

    private func sourceSheet(_ night: SleepNight) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text("Sleep recordings").font(.title2.bold())
                    Spacer()
                    Button("Done") { sheet = nil }
                }
                SleepCard {
                    Text("Selected · \(night.source)").font(.headline)
                    Text("\(night.windowLabel) · \(SleepText.duration(night.session.asleepDurationMs))")
                    if night.otherRecordings.isEmpty {
                        Text(history.legacy ? "No other recording details available" : "Only recording for this night")
                    }
                }
                ForEach(Array(night.otherRecordings.enumerated()), id: \.offset) { _, recording in
                    SleepCard {
                        Text("Saved · \(recording.source) · \(SleepText.duration(recording.asleepMs))").bold()
                        Text("Why \(night.source) was selected · \(recording.selectionReason)")
                        Text("Overlapping time isn’t added.").foregroundStyle(SleepColor.secondary)
                    }
                }
            }.padding()
        }.background(SleepColor.canvas.ignoresSafeArea())
    }
}

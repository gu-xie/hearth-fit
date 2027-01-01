import SwiftUI

extension WeekActivity {
    var tint: Color { ThemePalette.adaptive(token) }
}

struct WeekRing: View {
    let model: WeekRingModel
    let size: CGFloat

    var body: some View {
        let day = model.day
        let geometry = ScorecardRingGeometry(diameter: size)
        let scale = geometry.scale
        let divisor = max(day.target, day.trainingStrain)
        let split = day.strength / divisor
        let end = day.trainingStrain / divisor
        let tint = model.activity?.tint ?? Brand.secondary
        ZStack {
            Circle().stroke(model.suggestion?.tint ?? Brand.separator,
                style: StrokeStyle(lineWidth: geometry.stroke, dash: day.kind.isRecorded ? [] :
                    model.suggestion == nil ? [3.5 * scale, 4 * scale] : [4.2 * scale, 3.8 * scale]))
            if day.strength > 0, let strength = day.strengthActivity {
                Circle().trim(from: 0, to: split)
                    .stroke(strength.tint, lineWidth: geometry.stroke)
                    .rotationEffect(.degrees(-90))
            }
            if let cardio = day.cardioActivity {
                Circle().trim(from: split, to: end)
                    .stroke(cardio.tint, style: StrokeStyle(lineWidth: geometry.stroke, dash: [3.8 * scale, 2.4 * scale]))
                    .rotationEffect(.degrees(-90))
            }
            if day.inProgress {
                Circle().fill(Brand.accent).frame(width: 6.4 * scale, height: 6.4 * scale)
                    .overlay(Circle().stroke(Brand.surface, lineWidth: 1.4 * scale))
                    .background(Circle().fill(Brand.accent.opacity(0.24)).frame(width: 10.4 * scale, height: 10.4 * scale))
                    .offset(y: -geometry.radius).rotationEffect(.degrees(360 * end))
            }
            Text(model.glyph).font(.system(size: 18 * scale, weight: .heavy)).foregroundStyle(tint)
        }
        .frame(width: 2 * geometry.radius, height: 2 * geometry.radius).frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

struct WeekShares: View {
    let model: WeekRingModel
    var body: some View {
        if model.day.trainingStrain > 0 {
            Text(model.shares).font(.caption.monospacedDigit())
            GeometryReader { box in
                ZStack(alignment: .leading) {
                    Rectangle().fill(model.day.cardioActivity?.tint ?? Brand.separator)
                    Rectangle().fill(model.day.strengthActivity?.tint ?? Brand.separator)
                        .frame(width: box.size.width * CGFloat(model.percent) / 100)
                }.clipShape(Capsule())
            }.frame(height: 6).accessibilityHidden(true)
        }
    }
}

struct WeekRings: View {
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let models: [WeekRingModel]
    let today: Date
    let selected: Date?
    let select: (Date) -> Void

    var body: some View {
        let stacked = type > .xxLarge
        let layout = stacked ? AnyLayout(VStackLayout(spacing: 6)) : AnyLayout(HStackLayout(alignment: .top, spacing: 0))
        VStack(alignment: .leading, spacing: 10) {
            ViewThatFits {
                HStack { Text("Daily strain").bold(); Spacer(); Text("Tap a day for its timeline").font(.caption).foregroundStyle(Brand.secondary) }
                Text("Daily strain").bold()
            }
            layout {
                ForEach(Array(models.enumerated()), id: \.element.day.date) { index, model in
                    let day = model.day
                    let chosen = day.date == selected
                    Button { select(day.date) } label: {
                        if stacked {
                            HStack {
                                WeekRing(model: model, size: 46)
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(day.date.formatted(.dateTime.weekday(.wide).day())).bold()
                                    captions(model)
                                    WeekShares(model: model)
                                }.frame(maxWidth: .infinity, alignment: .leading)
                            }.padding(.vertical, 8).contentShape(Rectangle())
                        } else {
                            VStack(spacing: 4) {
                                GeometryReader { box in
                                    WeekRing(model: model, size: box.size.width < 49 ? 36 : 40)
                                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                                }.frame(height: 40)
                                Text(day.date.formatted(.dateTime.weekday(.abbreviated).day()))
                                    .font(.system(size: 11, weight: .bold))
                                    .foregroundStyle(day.date == today ? Brand.accent : .primary)
                                captions(model)
                            }
                            .font(.system(size: 10, weight: .semibold)).lineLimit(1).minimumScaleFactor(0.73)
                            .frame(minWidth: 44, maxWidth: .infinity).padding(.vertical, 7)
                            .contentShape(Rectangle())
                        }
                    }
                    .buttonStyle(.plain)
                    .background(chosen || day.date == today ? Brand.accent.opacity(0.1) : .clear, in: RoundedRectangle(cornerRadius: 9))
                    .overlay(RoundedRectangle(cornerRadius: 9).stroke(chosen ? Brand.accent : .clear))
                    .accessibilityLabel(model.spoken)
                    .accessibilityHint("Double tap to open timeline")
                    .accessibilityIdentifier("day.\(index)")
                    .accessibilityAddTraits(chosen ? .isSelected : [])
                }
            }.animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: selected)
            Text("▬ Strength     ┅ Cardio     ◯ Full ring = strain target")
                .font(.caption).foregroundStyle(Brand.secondary).frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder private func captions(_ model: WeekRingModel) -> some View {
        Text(model.title).foregroundStyle(Brand.secondary)
        ForEach(Array(model.captions.enumerated()), id: \.offset) { _, caption in
            Text(caption.text).foregroundStyle(caption.activity.tint)
        }
        Text(model.day.inProgress ? "Now" : model.metric)
            .foregroundStyle(model.day.inProgress || model.day.trainingSessions.count > 1 ? Brand.accent : Brand.secondary)
            .padding(.horizontal, model.day.trainingSessions.count > 1 ? 2 : 0)
        if let note = model.walkNote {
            Text(note)
                .font(.system(size: UIDevice.current.userInterfaceIdiom == .phone ? 8.5 : 9, weight: .semibold))
                .fontWidth(.condensed)
                .foregroundStyle(Brand.secondary)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
    }
}

struct WeekSuggestion: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let activity: WeekActivity?
    let today: WeekActivityDay?
    let daysAgo: Int?
    let hidden: Bool
    let toggle: () -> Void

    var body: some View {
        let tint = activity?.tint ?? Brand.accent
        HStack(alignment: .top) {
            if hidden {
                Text("Suggestion hidden. Your split is unchanged.").font(.subheadline)
                Spacer()
                Button("Undo", action: toggle).frame(minHeight: 44)
            } else {
                VStack(alignment: .leading, spacing: 5) {
                    Text("Suggestion · Tomorrow").textCase(.uppercase)
                        .font(.caption2.monospaced().bold()).tracking(1).foregroundStyle(tint)
                    Text(activity.map { $0.glyph + " " + $0.rawValue + " day" } ?? "Follow your usual plan")
                        .font(.title2.bold()).foregroundStyle(tint)
                    if let activity {
                        if let daysAgo {
                            let when = daysAgo == 0 ? "today" : daysAgo == 1 ? "yesterday" : "\(daysAgo) days ago"
                            Text("You last trained \(activity.rawValue.lowercased()) \(when).")
                        } else {
                            Text(activity == .rest ? "Leave space for a quieter day." :
                                 activity == .cardio ? "Cardio fits your recent rhythm." : "Next in your training split.")
                        }
                        Text("Based on your last 14 days" + (today?.readings.recovery.map { " · Recovery \($0) today" } ?? ""))
                            .font(.caption).foregroundStyle(Brand.secondary)
                    } else {
                        Text("Personal suggestions start after a few days of history.").foregroundStyle(Brand.secondary)
                    }
                }.font(.subheadline).accessibilityElement(children: .combine)
                Spacer(minLength: 0)
                Button {
                    toggle()
                    UIAccessibility.post(notification: .announcement, argument: "Suggestion hidden. Your split is unchanged. Undo.")
                } label: {
                    Image(systemName: "xmark").frame(width: 44, height: 44)
                }.accessibilityLabel("Dismiss tomorrow’s suggestion").accessibilityIdentifier("week.dismiss")
            }
        }.panel().animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: hidden)
    }
}

struct WeekBalance: View {
    let week: TrainingWeek
    var body: some View {
        let groups = TrainingGroup.splitGroups
        let total = groups.reduce(0) { $0 + week.totals[$1, default: 0] }
        if let group = groups.max(by: { remaining($0) < remaining($1) }), remaining(group) > 0 {
            Text("\(group.rawValue) · \(week.totals[group, default: 0]) of \(week.goals[group, default: 12]) sets")
                .font(.caption.bold()).foregroundStyle(Brand.secondary).padding(.vertical, 8)
        }
        if total > 0 {
            GeometryReader { box in
                HStack(spacing: 0) {
                    ForEach(groups, id: \.self) { group in
                        Rectangle().fill(WeekActivity(group: group)?.tint ?? Brand.secondary)
                            .frame(width: box.size.width * CGFloat(week.totals[group, default: 0]) / CGFloat(total))
                    }
                }.clipShape(Capsule())
            }.frame(height: 7).padding(.bottom, 10).accessibilityHidden(true)
        }
    }
    private func remaining(_ group: TrainingGroup) -> Int {
        week.goals[group, default: 12] - week.totals[group, default: 0]
    }
}

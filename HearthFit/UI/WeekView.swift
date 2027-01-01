import SwiftUI

struct WeekView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.calendar) private var calendar
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var editing = false
    @State private var choosingMethod = false
    @State private var offset = 0
    @State private var selected: Date?
    @State private var preview: MovementRoutine?

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { now in
            let date = calendar.date(byAdding: .weekOfYear, value: offset, to: now.date) ?? now.date
            let week = TrainingWeek(log: store.log, at: date, calendar: calendar)
            TrainingPage(spacing: 18) { columns in
                PageHeader("Week") {
                    if let first = week.days.first, let last = week.days.last {
                        HStack(spacing: 0) {
                            weekStep(-1)
                            Text((first.date..<last.date).formatted(.interval.month(.abbreviated).day()))
                                .font(.footnote.weight(.semibold))
                                .fixedSize(horizontal: false, vertical: true)
                            weekStep(1).disabled(offset == 0).opacity(offset == 0 ? 0.4 : 1)
                        }
                    }
                }
                columns {
                    VStack(alignment: .leading, spacing: 15) {
                        VStack(alignment: .leading, spacing: 5) {
                            HStack(alignment: .firstTextBaseline) {
                                Text("\(week.credited) of \(week.target) sets")
                                    .font(.title3.bold().monospacedDigit()).tracking(-0.4)
                                Spacer()
                                let progress = Double(week.credited) / Double(max(week.target, 1))
                                Text(progress.formatted(.percent.precision(.fractionLength(0))))
                                    .font(.subheadline.weight(.semibold).monospacedDigit()).foregroundStyle(Brand.accent)
                            }
                            if let count = week.totals[.core] {
                                Text(count == 1 ? "1 Core set tracked separately" : "\(count) Core sets tracked separately")
                                    .font(.subheadline.weight(.medium)).foregroundStyle(Brand.color(for: .core))
                                    .fixedSize(horizontal: false, vertical: true)
                                    .accessibilityIdentifier("weekCoreTotal")
                            }
                        }
                        if type > .xxLarge {
                            readableDays(week)
                        } else {
                            WeekMatrix(week: week, selected: $selected)
                            if let picked = week.days.first(where: { $0.date == selected }) {
                                dayDetail(picked)
                            } else {
                                Label("Tap a day to see the lifts behind its sets.", systemImage: "hand.tap")
                                    .font(.footnote).foregroundStyle(Brand.secondary)
                            }
                        }
                        if offset == 0 { rotation }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    .animation(reduceMotion ? nil : .easeInOut(duration: 0.22), value: selected)
                    VStack(alignment: .leading, spacing: 0) {
                        let heading = type.isAccessibilitySize
                            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                            : AnyLayout(HStackLayout(spacing: 8))
                        heading {
                            SectionHeading("Sets by group")
                            if !type.isAccessibilitySize { Spacer() }
                            Button("Edit goals") { editing = true }
                                .font(.subheadline.weight(.medium)).foregroundStyle(Brand.accent).frame(minHeight: 44)
                        }
                        Rule()
                        ForEach(TrainingGroup.splitGroups, id: \.self) { group in
                            let goal = week.goals[group, default: 12]
                            let done = week.totals[group, default: 0]
                            VStack(spacing: 10) {
                                HStack(spacing: 10) {
                                    Text(group.rawValue).font(.subheadline.weight(.semibold))
                                    Text("\(done) / \(goal)").monospacedDigit().foregroundStyle(Brand.secondary)
                                    Spacer()
                                    if done >= goal {
                                        Label("Goal met", systemImage: "checkmark").foregroundStyle(Brand.success)
                                    } else {
                                        Text("\(goal - done) to go").foregroundStyle(Brand.secondary)
                                    }
                                }.font(.footnote)
                                SetTally(count: done, goal: goal, color: Brand.color(for: group))
                            }
                            .padding(.vertical, 13)
                            .accessibilityElement(children: .combine)
                            Rule()
                        }
                        if let count = week.totals[.core] {
                            LabeledContent("Core", value: count == 1 ? "1 set" : "\(count) sets")
                                .font(.subheadline.weight(.semibold))
                                .padding(.vertical, 13)
                            Rule()
                        }
                        Text("Warm-ups don’t count. Core sets are tracked separately from split goals.")
                            .font(.caption).foregroundStyle(Brand.secondary).padding(.top, 14)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .sheet(isPresented: $editing) { TargetEditor(goals: store.log.weeklyGoal) }
        .sheet(isPresented: $choosingMethod) { MethodPickerView() }
        .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
    }

    private var rotation: some View {
        let days = store.upcomingDays
        return VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 8) {
                SplitMark(method: store.log.method, scale: 0.8)
                Text(store.log.method.rawValue).font(.subheadline.weight(.semibold))
                Spacer(minLength: 0)
                if store.log.active == nil {
                    Button("Change") { choosingMethod = true }
                        .font(.footnote.weight(.semibold)).frame(minHeight: 44)
                        .accessibilityLabel("Change training split")
                        .accessibilityIdentifier("weekMethod")
                } else {
                    IndexLabel("In progress")
                }
            }
            if let target = store.log.trainingDaysPerWeek {
                Text("\(target) \(target == 1 ? "day" : "days") per week")
                    .font(.footnote.weight(.semibold)).foregroundStyle(Brand.secondary)
                    .accessibilityIdentifier("weeklyTrainingDays")
            }
            if days.count == 1 {
                Text("Train push, pull and legs each session.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
            } else {
                let layout = type > .xxLarge || days.count > 3
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 5))
                    : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    ForEach(Array(days.enumerated()), id: \.offset) { index, day in
                        HStack(spacing: 8) {
                            if index > 0 {
                                Image(systemName: "arrow.right").font(.caption2.weight(.medium))
                                    .foregroundStyle(Brand.control)
                            }
                            Text(day.shortTitle)
                                .font(.footnote.weight(index == 0 ? .semibold : .regular))
                                .foregroundStyle(index == 0 ? Brand.accent : Brand.secondary)
                        }
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Training order. " + days.map(\.rawValue).joined(separator: ", then "))
                .accessibilityIdentifier("trainingOrder")
            }
        }
        .padding(.horizontal, 13)
        .padding(.top, store.log.active == nil ? 0 : 12)
        .padding(.bottom, 13)
        .background(Brand.surface, in: Plate(cut: 9))
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.23), value: days)
    }

    private func weekStep(_ step: Int) -> some View {
        Button {
            offset = min(0, offset + step)
            selected = nil
        } label: {
            Image(systemName: step < 0 ? "chevron.left" : "chevron.right")
                .font(.footnote.bold()).frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .accessibilityLabel(step < 0 ? "Previous week" : "Next week")
    }

    private func readableDays(_ week: TrainingWeek) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(Array(week.days.enumerated()), id: \.element.id) { index, day in
                let chosen = day.date == selected
                Rule()
                Button { selected = chosen ? nil : day.date } label: {
                    HStack {
                        Text(day.date.formatted(.dateTime.weekday(.abbreviated).day()))
                        Spacer()
                        Text(day.total == 1 ? "1 set" : "\(day.total) sets")
                            .monospacedDigit().foregroundStyle(Brand.secondary)
                        Image(systemName: chosen ? "chevron.up" : "chevron.down")
                            .font(.caption2).foregroundStyle(Brand.accent)
                    }
                    .font(.footnote).frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("day.\(index)")
                .accessibilityAddTraits(chosen ? .isSelected : [])
                if chosen { dayDetail(day) }
            }
        }
    }

    private func dayDetail(_ day: TrainingDay) -> some View {
        let sessions = store.log.history + [store.log.active].compactMap { $0 }
        let sets = sessions.flatMap(\.workingSets).filter { calendar.isDate($0.loggedAt, inSameDayAs: day.date) }
        let counts = Dictionary(grouping: sets, by: \.exercise)
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(day.date.formatted(.dateTime.weekday(.wide).month(.abbreviated).day()))
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Text(day.total == 1 ? "1 work set" : "\(day.total) work sets")
                    .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
            }
            CardioEntries(date: day.date, origin: "week")
            ForEach(Exercise.allCases.filter { counts[$0] != nil }) { lift in
                Button {
                    preview = MovementRoutine(exercise: lift)
                } label: {
                    HStack {
                        Image(systemName: "play.circle.fill").font(.body)
                            .foregroundStyle(Brand.color(for: lift.muscle.group))
                        Text(lift.title).multilineTextAlignment(.leading)
                        Spacer()
                        Text(String(counts[lift]?.count ?? 0)).monospacedDigit()
                    }
                    .font(.footnote)
                    .frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("watch.\(lift.rawValue)")
                .accessibilityHint("Preview this movement")
            }
        }.panel()
    }
}

private struct WeekMatrix: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var days
    let week: TrainingWeek
    @Binding var selected: Date?
    @ScaledMetric(relativeTo: .caption) private var row = 29
    @ScaledMetric(relativeTo: .caption) private var header = 42
    @ScaledMetric(relativeTo: .caption) private var column = 44

    var body: some View {
        ViewThatFits(in: .horizontal) {
            matrix
            ScrollView(.horizontal, showsIndicators: true) { matrix }
        }
    }

    private var matrix: some View {
        HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 4) {
                Color.clear.frame(height: header)
                ForEach(TrainingGroup.allCases, id: \.self) { group in
                    Text(group.rawValue).font(.caption.weight(.semibold))
                        .foregroundStyle(Brand.color(for: group))
                        .fixedSize().frame(height: row)
                }
            }.padding(.trailing, 9)
            ForEach(Array(week.days.enumerated()), id: \.element.id) { index, day in
                let chosen = day.date == selected
                Button { selected = chosen ? nil : day.date } label: {
                    VStack(spacing: 4) {
                        VStack(spacing: 2) {
                            Text(day.date.formatted(.dateTime.weekday(.narrow))).font(.caption2)
                                .foregroundStyle(Brand.secondary)
                            Text(day.date.formatted(.dateTime.day())).font(.subheadline.weight(.semibold).monospacedDigit())
                                .foregroundStyle(Calendar.current.isDateInToday(day.date) ? Brand.accent : Brand.text)
                        }.frame(height: header)
                        ForEach(TrainingGroup.allCases, id: \.self) { group in
                            let count = day.sets[group, default: 0]
                            let color = Brand.color(for: group)
                            Text(count > 0 ? String(count) : "·")
                                .font(.footnote.weight(.semibold).monospacedDigit())
                                .frame(maxWidth: .infinity)
                                .frame(height: row)
                                .foregroundStyle(count > 0 ? Brand.canvas : Brand.control)
                                .background(count > 0 ? color : Brand.raised, in: Plate(cut: 5))
                                .padding(.horizontal, 2)
                        }
                    }
                    .frame(minWidth: column, maxWidth: .infinity)
                    .padding(.bottom, 6)
                    .overlay(alignment: .bottom) {
                        if chosen {
                            Plate(cut: 1).fill(Brand.accent).frame(height: 3)
                                .matchedGeometryEffect(id: "day", in: days)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("day.\(index)")
                .accessibilityLabel(day.date.formatted(.dateTime.weekday(.wide).month(.wide).day()))
                .accessibilityValue(TrainingGroup.allCases.map { "\($0.rawValue) \(day.sets[$0, default: 0])" }.joined(separator: ", "))
                .accessibilityAddTraits(chosen ? .isSelected : [])
            }
        }
        .animation(reduceMotion ? nil : .spring(duration: 0.30, bounce: 0.10), value: selected)
    }
}

struct SetTally: View {
    let count: Int
    let goal: Int
    let color: Color

    var body: some View {
        Canvas { context, size in
            let width = size.width / CGFloat(max(1, goal))
            let gap = min(4, width * 0.23)
            for index in 0..<goal {
                let frame = CGRect(x: CGFloat(index) * width, y: 0, width: width - gap, height: size.height)
                let plate = Plate(cut: 3).path(in: frame)
                context.fill(plate, with: .color(index < count ? color : Brand.separator))
            }
        }
        .frame(height: 11)
        .accessibilityHidden(true)
    }
}

private struct TargetEditor: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State var goals: [TrainingGroup: Int]

    var body: some View {
        NavigationStack {
            Form {
                Section("Working sets per week") {
                    ForEach(TrainingGroup.splitGroups, id: \.self) { group in
                        Stepper("\(group.rawValue) · \(goals[group, default: 12])", value: Binding(
                            get: { goals[group, default: 12] },
                            set: { goals[group] = $0 }
                        ), in: 1...100)
                    }
                }
            }
            .navigationTitle("Weekly targets")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        if store.save({ $0.weeklyGoal = goals }) { dismiss() }
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

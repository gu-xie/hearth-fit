import SwiftUI

struct WeekView: View {
    @Environment(HealthV5Store.self) private var health
    @Environment(WorkoutStore.self) private var store
    @Environment(\.calendar) private var calendar
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var editing = false
    @State private var choosingMethod = false
    @State private var offset = 0
    @State private var selected: Date?
    @State private var preview: MovementRoutine?

    @AppStorage("week.hiddenSuggestion") private var hiddenDate = 0.0
    @State private var detail: TodayLatestReadingDetail?

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { clock in
            let now = health.resolvedLiveDate(timelineDate: clock.date)
            let date = calendar.date(byAdding: .weekOfYear, value: offset, to: now) ?? now
            let week = TrainingWeek(log: store.displayLog, at: date, calendar: calendar, rolling: store.pairedHistory != nil)
            content(week: week, summary: summary(at: date, now: now), now: now)
        }
        .workoutStartPane()
        .blocksWorkoutStart(editing || choosingMethod || detail != nil || preview != nil)
        .sheet(isPresented: $editing) { TargetEditor(goals: store.log.weeklyGoal) }
        .sheet(isPresented: $choosingMethod) { MethodPickerView() }
        .sheet(isPresented: Binding(get: { detail != nil }, set: { if !$0 { detail = nil } })) {
            if let detail {
                ScrollView { TodayRingDetailContent(detail: detail, onClose: { self.detail = nil }).padding() }
                    .presentationDetents([.medium, .large])
            }
        }
        .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
    }

    private func summary(at date: Date, now: Date) -> WeekActivitySummary {
        let today = calendar.startOfDay(for: now)
        let start = calendar.date(byAdding: .day, value: -14, to: date) ?? date
        var readings: [Date: WeekDayReadings] = [:]
        if let history = store.pairedHistory {
            for row in history.projection?.rows(.week, through: date) ?? [] {
                guard let day = row.day,
                      let key = VaultTrendsDateFormat.parseDay(day.date, calendar: calendar) else { continue }
                readings[key] = WeekDayReadings(steps: day.steps, sleepMinutes: day.summary.sleepMinutes,
                    recovery: day.readiness, canonicalLoad: day.strainMilli.map { Double($0) / 1000 })
            }
        } else {
            let repo = health.trendsRepository as? VaultBackedHealthV5TrendsRepository
            let records = (try? repo?.dailyReadings(from: start, through: today)) ?? [:]
            readings = records.mapValues {
                WeekDayReadings(steps: $0.steps, sleepMinutes: $0.sleepMinutes, recovery: $0.readiness)
            }
            let state = health.snapshot
            readings[today] = WeekDayReadings(
                steps: records[today]?.steps ?? state.activityLoad.steps,
                sleepMinutes: state.primarySleepSelection?.primary.asleepMinutes ?? records[today]?.sleepMinutes,
                recovery: records[today]?.readiness ?? state.readiness.effectiveScore
            )
            for entry in health.sleepHistory.days {
                if let day = VaultTrendsDateFormat.parseDay(entry.id, calendar: calendar), day >= start {
                    readings[day, default: WeekDayReadings()].sleepMinutes = entry.night?.minutes
                }
            }
        }
        if let plan = store.log.dayPlanOverride, plan.kind == .cardio,
           let first = calendar.dateInterval(of: .weekOfYear, for: date)?.start {
            for offset in 0..<7 {
                if let day = calendar.date(byAdding: .day, value: offset, to: first),
                   DayPlanOverride.dateKey(for: day, calendar: calendar) == plan.date {
                    readings[day, default: WeekDayReadings()].planned = true
                }
            }
        }
        let selection = store.pairedHistory?.selection(.week, through: date)
        var imports = selection?.workouts ?? store.displayWorkouts
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-week-activity-fixture") {
            let fixtures: [(Int, HealthWorkout.Activity, Int)] = [
                (3, .run, 37), (2, .walk, 28), (1, .run, 30), (1, .strength, 22), (0, .ride, 35)
            ]
            for (back, activity, minutes) in fixtures {
                let day = calendar.date(byAdding: .day, value: -back, to: today) ?? today
                let start = day.addingTimeInterval(activity == .strength ? 54000 : 25200)
                let duration = TimeInterval(minutes * 60)
                imports.append(HealthWorkout(id: UUID(), title: String(describing: activity).capitalized,
                    activity: activity, source: "Watch", startedAt: start, endedAt: start.addingTimeInterval(duration), duration: duration))
                readings[day] = WeekDayReadings(sleepMinutes: 440)
            }
        }
        #endif
        return WeekActivitySummary(at: date, now: now, sessions: selection?.sessions ?? store.log.history, active: store.log.active,
            imports: imports, readings: readings, nextSplit: store.upcomingDays.dropFirst().first ?? store.upcomingDays.first ?? .full,
            unit: .resolve(healthSettings: store.log.health), calendar: calendar, rolling: store.pairedHistory != nil)
    }

    private func content(week: TrainingWeek, summary: WeekActivitySummary, now: Date) -> some View {
        let today = calendar.startOfDay(for: now)
        let hidden = hiddenDate == today.timeIntervalSince1970
        let models = summary.rings(showSuggestion: !hidden)
        return DuoSplitPane(spacing: 12, leadingFraction: 0.52) { wide in
            if wide || selected == nil {
                PageHeader("Week") {
                    if let first = week.days.first, let last = week.days.last {
                        HStack(spacing: 0) {
                            weekStep(-1)
                            Text((first.date..<last.date).formatted(.interval.month(.abbreviated).day()))
                                .font(.footnote.weight(.semibold))
                            weekStep(1).disabled(offset == 0).opacity(offset == 0 ? 0.4 : 1)
                        }
                    }
                }
            } else {
                Button { selected = nil } label: {
                    Label("Week", systemImage: "chevron.left").frame(minHeight: 44)
                }.keyboardShortcut(.cancelAction).accessibilityIdentifier("week.back")
            }
        } leading: { wide in
            if wide || selected == nil {
                VStack(alignment: .leading, spacing: 14) {
                    if health.snapshot.connection == .offline {
                        HStack {
                            VStack(alignment: .leading) {
                                Text("Offline · showing saved week")
                                if let cached = health.snapshot.recordedSources.first {
                                    Text(cached.lastSyncedText).foregroundStyle(Brand.secondary)
                                }
                            }
                            Spacer()
                            Button("Retry") { Task { await health.onRefreshTrends?() } }.frame(minHeight: 44)
                        }.font(.footnote)
                    }
                    if offset == 0 {
                        WeekSuggestion(activity: summary.suggestion, today: summary.days.first { $0.date == today },
                                       daysAgo: summary.lastTrainedDaysAgo, hidden: hidden) {
                            hiddenDate = hidden ? 0 : today.timeIntervalSince1970
                        }
                    }
                    progress(week, activeDays: summary.activeDays)
                    WeekRings(models: models, today: today, selected: selected ?? (wide ? summary.selectedDate : nil)) {
                        selected = $0
                    }
                    balance(week).panel()
                    if offset == 0 { rotation }
                }
            }
        } trailing: { wide in
            if let model = models.first(where: { $0.day.date == (selected ?? (wide ? summary.selectedDate : nil)) }) {
                VStack(alignment: .leading, spacing: 12) {
                    timeline(model, today: today)
                    if let day = week.days.first(where: { $0.date == model.day.date }), day.total > 0 {
                        dayDetail(day)
                    }
                }.id(model.day.date)
            }
        }
        .id(selected == nil)
        .onChange(of: week.days.first?.date) { _, _ in selected = nil }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: selected)
    }

    private func timeline(_ model: WeekRingModel, today: Date) -> some View {
        let day = model.day
        let key = VaultTrendsDateFormat.formatDay(day.date, calendar: calendar)
        let night = health.sleepHistory.days.first { $0.id == key }?.night
        let sleep = day.readings.sleepMinutes.map { ($0, "Overnight", night?.source ?? "Health") }
        let stages = day.date == today ? health.snapshot.primarySleepSelection.map {
            TodayTimelineLiveAdapter.buildSleepSegments(from: $0.primary)
        } : nil
        let feed = TodayTimelinePresentationBuilder.build(from: day.timeline, historicalSleep: sleep,
            sleepGoalMinutes: health.snapshot.bedtime.sleepGoal.minutes, sleepStages: night?.summarySegments ?? stages ?? [],
            dayWorkouts: day.workouts, includeOvernightSummary: true)
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                WeekRing(model: model, size: 68)
                VStack(alignment: .leading, spacing: 4) {
                    Text(day.date.formatted(.dateTime.weekday(.wide).month(.abbreviated).day()))
                        .font(.title3.bold()).accessibilityIdentifier("week.timeline.date")
                    Text(day.kind == .planned ? "Planned, not logged" : ([model.title] + model.names).joined(separator: " · "))
                    if day.kind.isRecorded { Text(model.strain).foregroundStyle(Brand.secondary) }
                }
            }
            WeekShares(model: model)
            if feed.pastFeedItems.isEmpty {
                Text(model.suggestion != nil ? "A suggestion only. Your split is unchanged." :
                    day.kind == .ahead ? "Ahead" : "No activities recorded.")
            } else {
                TodayPastTimelineSection(presentation: feed, onSelectCard: { card in
                    if card.kind == .sleep {
                        health.sleepDestination = SleepDestination(origin: "Week", day: day.date < today ? key : nil)
                    } else { detail = feed.detail(for: card) }
                },
                    onQuickMerge: { health.mergeCanonicalWorkout(id: $0) }, heading: "DAY TIMELINE").padding(.horizontal, -12)
            }
        }.font(.subheadline)
    }

    private func progress(_ week: TrainingWeek, activeDays: Int) -> some View {
        let fraction = Double(week.credited) / Double(max(week.target, 1))
        return VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("\(week.credited) of \(week.target) sets").font(.title3.bold())
                Spacer()
                Text(fraction.formatted(.percent.precision(.fractionLength(0)))).foregroundStyle(Brand.accent)
            }
            ProgressView(value: fraction).tint(Brand.accent)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: fraction)
            HStack {
                if let count = week.totals[.core] {
                    Text(count == 1 ? "1 Core set tracked separately" : "\(count) Core sets tracked separately")
                        .foregroundStyle(Brand.secondary).accessibilityIdentifier("weekCoreTotal")
                }
                Spacer()
                Text(activeDays == 1 ? "1 active day" : "\(activeDays) active days").foregroundStyle(Brand.success)
            }.font(.caption.weight(.semibold))
        }.monospacedDigit()
    }

    private func balance(_ week: TrainingWeek) -> some View {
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
            WeekBalance(week: week)
            Rule()
            ForEach(TrainingGroup.splitGroups, id: \.self) { group in
                let goal = week.goals[group, default: 12]
                let done = week.totals[group, default: 0]
                let activity = WeekActivity(group: group)
                let tint = activity?.tint ?? Brand.secondary
                VStack(spacing: 10) {
                    HStack(spacing: 10) {
                        Text((activity.map { $0.glyph + " " } ?? "") + group.rawValue)
                            .foregroundStyle(tint).font(.subheadline.weight(.semibold))
                        Text("\(done) / \(goal)").monospacedDigit().foregroundStyle(Brand.secondary)
                        Spacer()
                        if done >= goal {
                            Label("Goal met", systemImage: "checkmark").foregroundStyle(Brand.success)
                        } else {
                            Text("\(goal - done) to go").foregroundStyle(Brand.secondary)
                        }
                    }.font(.footnote)
                    SetTally(count: done, goal: goal, color: tint)
                }
                .padding(.vertical, 13)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(group.rawValue), \(done) of \(goal) sets, " + (done >= goal ? "goal met" : "\(goal - done) to go"))
                Rule()
            }
            if let count = week.totals[.core] {
                LabeledContent("Core", value: count == 1 ? "1 set" : "\(count) sets")
                    .font(.subheadline.weight(.semibold))
                    .padding(.vertical, 13)
                Rule()
            }
            Text("Warm-ups don’t count toward sets. Any movement counts toward active days.")
                .font(.caption).foregroundStyle(Brand.secondary).padding(.top, 14)
        }.frame(maxWidth: .infinity, alignment: .leading)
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
                    IndexLabel("In progress").accessibilityLabel("Workout in progress, split change paused")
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
                            let activity = WeekActivity(split: day)
                            Text(activity.glyph + " " + day.shortTitle)
                                .font(.footnote.weight(index == 0 ? .semibold : .regular))
                                .foregroundStyle(activity.tint)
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
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.16), value: days)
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

    private func dayDetail(_ day: TrainingDay) -> some View {
        let sessions = store.displayLog.history + [store.log.active].compactMap { $0 }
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
    @Environment(HealthV5Store.self) private var health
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

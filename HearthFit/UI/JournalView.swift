import SwiftUI

struct JournalView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.calendar) private var calendar
    @State private var inspecting: TrainingSession?
    @State private var imported: HealthWorkout?
    @State private var period = TrainingJourney.Period.all
    @State private var searching = false
    @State private var query = ""
    @State private var displayedMonth = Date.now
    @State private var selectedDay: Date?
    @FocusState private var focused: Bool
    let onReplay: () -> Void

    var body: some View {
        let hasHistory = !store.log.history.isEmpty || !store.health.workouts.isEmpty
        let journey = TrainingJourney(sessions: store.log.history, imports: store.health.workouts,
                                      period: period, search: query, calendar: calendar)
        let filteredEntries: [JournalWorkout] = {
            guard let selectedDay else { return journey.entries }
            return journey.entries.filter { calendar.isDate($0.start, inSameDayAs: selectedDay) }
        }()
        TrainingPage {
            HStack {
                PageTitle("Journal")
                if hasHistory || searching {
                    Button {
                        searching.toggle()
                        query = ""
                        focused = searching
                    } label: {
                        Image(systemName: searching ? "xmark" : "magnifyingglass")
                            .font(.body.weight(.medium))
                            .frame(width: 44, height: 44).contentShape(Rectangle())
                    }
                    .foregroundStyle(Brand.accent)
                    .accessibilityLabel(searching ? "Close search" : "Search journal")
                }
            }
            if searching {
                TextField("Exercise, gym, activity or source", text: $query)
                    .focused($focused).font(.subheadline)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .submitLabel(.search).textFieldStyle(.roundedBorder)
                    .accessibilityIdentifier("journalSearch")
            } else {
                HealthButton()
            }
            if hasHistory {
                Picker("Time period", selection: $period) {
                    ForEach(TrainingJourney.Period.allCases, id: \.self) { range in
                        Text(range.rawValue).tag(range)
                    }
                }
                .pickerStyle(.segmented)
                if journey.entries.isEmpty {
                    Text("No matching workouts. Try another period or search.")
                        .font(.subheadline).foregroundStyle(Brand.secondary)
                } else {
                    if !searching { JourneySummary(journey: journey) }
                    if let selectedDay {
                        HStack {
                            Text(selectedDay.formatted(date: .abbreviated, time: .omitted))
                                .font(.footnote.weight(.semibold))
                                .foregroundStyle(Brand.accent)
                            Spacer()
                            Button("Clear day") {
                                self.selectedDay = nil
                            }
                            .font(.footnote.weight(.semibold))
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                            .accessibilityIdentifier("clearCalendarDay")
                        }
                    }
                    if filteredEntries.isEmpty {
                        Text("No workouts logged on this day.")
                            .font(.subheadline).foregroundStyle(Brand.secondary)
                    } else {
                        rows(filteredEntries)
                    }
                    if !searching {
                        let periodSessions = journey.entries.compactMap { entry -> TrainingSession? in
                            if case .local(let session) = entry { return session }
                            return nil
                        }
                        let periodImports = journey.entries.compactMap { entry -> HealthWorkout? in
                            if case .imported(let workout) = entry { return workout }
                            return nil
                        }
                        HistoryCalendarCard(
                            month: $displayedMonth,
                            selectedDay: $selectedDay,
                            sessions: periodSessions,
                            imported: periodImports,
                            calendar: calendar
                        )
                    }
                }
            } else {
                SteelBar(draftingLines: true).frame(height: 86)
                SectionHeading("Your first page")
                Text("Finish a workout to see every set here, or bring in your history from Apple Health.")
                    .font(.subheadline).foregroundStyle(Brand.secondary)
            }
        }
        .scrollDismissesKeyboard(.interactively)
        .refreshable { await store.health.refresh(in: store) }
        .sheet(item: $inspecting) { session in
            SessionDetail(session: session, onReplay: onReplay)
        }
        .sheet(item: $imported) { workout in
            HealthWorkoutDetail(workout: workout)
        }
        .onChange(of: store.health.workouts) {
            if let imported { self.imported = store.health.workouts.first { $0.id == imported.id } }
        }
        .onChange(of: hasHistory) { _, present in
            if !present {
                searching = false
                query = ""
                selectedDay = nil
            }
        }
        .onChange(of: period) {
            selectedDay = nil
        }
    }

    private func rows(_ history: [JournalWorkout]) -> some View {
        LazyVStack(spacing: 0) {
            ForEach(Array(history.enumerated()), id: \.element.id) { index, entry in
                if index == 0 || !calendar.isDate(history[index - 1].start, equalTo: entry.start, toGranularity: .month) {
                    IndexLabel(entry.start.formatted(.dateTime.month(.wide).year()))
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.top, 10).padding(.bottom, 8)
                    Rule()
                }
                switch entry {
                case .local(let session):
                    Button { inspecting = session } label: { JournalEntry(session: session) }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("history.\(index)")
                case .imported(let workout):
                    Button { imported = workout } label: { HealthJournalEntry(workout: workout) }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("healthHistory.\(index)")
                }
                Rule()
            }
        }
    }
}

private struct HistoryCalendarCard: View {
    @Binding var month: Date
    @Binding var selectedDay: Date?
    let sessions: [TrainingSession]
    let imported: [HealthWorkout]
    let calendar: Calendar

    private var weekdaySymbols: [String] {
        let symbols = calendar.veryShortStandaloneWeekdaySymbols
        let first = max(0, min(symbols.count - 1, calendar.firstWeekday - 1))
        return Array(symbols[first...] + symbols[..<first])
    }

    var body: some View {
        let grid = TrainingCalendar.monthGrid(for: month, sessions: sessions, imported: imported, calendar: calendar)
        let columns = Array(repeating: GridItem(.flexible(), spacing: 2), count: 7)
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Button {
                    if let prev = calendar.date(byAdding: .month, value: -1, to: month) {
                        month = prev
                    }
                } label: {
                    Image(systemName: "chevron.left")
                        .font(.footnote.bold())
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .foregroundStyle(Brand.accent)
                .accessibilityLabel("Previous month")
                .accessibilityIdentifier("calendarPrevMonth")

                Spacer()
                Text(TrainingCalendar.monthTitle(for: month, calendar: calendar))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .accessibilityIdentifier("calendarMonthTitle")
                Spacer()

                Button {
                    if let next = calendar.date(byAdding: .month, value: 1, to: month) {
                        month = next
                    }
                } label: {
                    Image(systemName: "chevron.right")
                        .font(.footnote.bold())
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .foregroundStyle(Brand.accent)
                .accessibilityLabel("Next month")
                .accessibilityIdentifier("calendarNextMonth")
            }
            LazyVGrid(columns: columns, spacing: 4) {
                ForEach(Array(weekdaySymbols.enumerated()), id: \.offset) { _, symbol in
                    Text(symbol)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(Brand.secondary)
                        .frame(maxWidth: .infinity)
                        .accessibilityHidden(true)
                }
                ForEach(grid) { day in
                    let isSelected = selectedDay.map { calendar.isDate($0, inSameDayAs: day.id) } ?? false
                    Button {
                        if isSelected {
                            selectedDay = nil
                        } else {
                            selectedDay = day.id
                        }
                    } label: {
                        VStack(spacing: 3) {
                            Text("\(day.dayNumber)")
                                .font(.caption.monospacedDigit().weight(isSelected ? .bold : .regular))
                                .foregroundStyle(
                                    isSelected ? Brand.onAccent
                                        : (day.inMonth ? Brand.text : Brand.secondary.opacity(0.6))
                                )
                            HStack(spacing: 3) {
                                if day.localSessions > 0 {
                                    Circle()
                                        .fill(isSelected ? Brand.onAccent : Brand.accent)
                                        .frame(width: 5, height: 5)
                                }
                                if day.importedWorkouts > 0 {
                                    Circle()
                                        .fill(isSelected ? Brand.onAccent : Brand.success)
                                        .frame(width: 5, height: 5)
                                }
                            }
                            .frame(height: 5)
                        }
                        .frame(maxWidth: .infinity, minHeight: 36)
                        .background(
                            isSelected ? Brand.accent : (day.inMonth ? Brand.raised.opacity(0.45) : Color.clear),
                            in: Plate(cut: 4)
                        )
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(day.id.formatted(date: .abbreviated, time: .omitted))
                    .accessibilityValue("\(day.localSessions) Hearth Fit, \(day.importedWorkouts) Health")
                    .accessibilityAddTraits(isSelected ? .isSelected : [])
                }
            }
            HStack(spacing: 14) {
                HStack(spacing: 5) {
                    Circle().fill(Brand.accent).frame(width: 6, height: 6)
                    Text("Hearth Fit")
                }
                HStack(spacing: 5) {
                    Circle().fill(Brand.success).frame(width: 6, height: 6)
                    Text("Apple Health")
                }
                Spacer()
            }
            .font(.caption)
            .foregroundStyle(Brand.secondary)
        }
        .padding(12)
        .background(Brand.surface, in: Plate(cut: 10))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("journalCalendar")
    }
}

private struct JourneySummary: View {
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityDifferentiateWithoutColor) private var differentiate
    let journey: TrainingJourney

    var body: some View {
        let stats = type > .xxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6))
            : AnyLayout(HStackLayout(alignment: .top, spacing: 10))
        VStack(alignment: .leading, spacing: 12) {
            stats {
                metric(String(journey.entries.count), journey.entries.count == 1 ? "Workout" : "Workouts")
                metric(String(journey.days), journey.days == 1 ? "Active day" : "Active days")
                metric(duration(journey.elapsed), "Time")
            }
            let peak = max(1, journey.buckets.map(\.total).max() ?? 0)
            HStack(alignment: .bottom, spacing: journey.buckets.count > 20 ? 3 : 6) {
                ForEach(journey.buckets) { bin in
                    let scale = CGFloat(64) / CGFloat(peak)
                    VStack(spacing: 1) {
                        if bin.imported > 0 {
                            Plate(cut: 3).fill(Brand.success)
                                .frame(height: max(3, CGFloat(bin.imported) * scale))
                                .overlay {
                                    if differentiate { Image(systemName: "plus").font(.system(size: 9)).foregroundStyle(.black) }
                                }
                        }
                        if bin.local > 0 {
                            Plate(cut: 3).fill(Brand.accent).frame(height: max(3, CGFloat(bin.local) * scale))
                        }
                        if bin.total == 0 {
                            Rectangle().fill(Brand.separator).frame(height: 3)
                        }
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("\(label(bin.id)), \(bin.local) in Hearth Fit, \(bin.imported) from Apple Health")
                }
            }
            .frame(height: 66, alignment: .bottom)
            HStack {
                if let first = journey.buckets.first { IndexLabel(label(first.id)) }
                Spacer()
                if let last = journey.buckets.last { IndexLabel(label(last.id)) }
            }
            let legend = type.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading))
                : AnyLayout(HStackLayout(spacing: 16))
            legend {
                Label("\(journey.localCount) in Hearth Fit", systemImage: "dumbbell.fill").foregroundStyle(Brand.accent)
                if journey.importedCount > 0 {
                    Label("\(journey.importedCount) from Health", systemImage: "heart.fill").foregroundStyle(Brand.success)
                }
            }
            .font(.caption.weight(.medium))
            if journey.workingSets > 0 {
                Text("\(journey.workingSets) \(journey.workingSets == 1 ? "work set" : "work sets") logged in Hearth Fit")
                    .font(.footnote).foregroundStyle(Brand.secondary)
            }
        }
    }

    private func label(_ date: Date) -> String {
        switch journey.unit {
        case .day, .weekOfYear: date.formatted(.dateTime.month(.abbreviated).day())
        case .month: date.formatted(.dateTime.month(.abbreviated).year())
        default: date.formatted(.dateTime.year())
        }
    }

    private func metric(_ value: String, _ label: String) -> some View {
        let layout = type > .xxLarge
            ? AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: 12))
            : AnyLayout(VStackLayout(alignment: .leading, spacing: 5))
        return layout {
            Text(value).font(.title3.bold().monospacedDigit()).tracking(-0.4)
            IndexLabel(label)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

private struct HealthJournalEntry: View {
    let workout: HealthWorkout

    var body: some View {
        HStack(alignment: .top, spacing: 13) {
            VStack(spacing: 2) {
                Text(workout.startedAt.formatted(.dateTime.day(.twoDigits))).font(.title3.bold().monospacedDigit())
                IndexLabel(workout.startedAt.formatted(.dateTime.weekday(.abbreviated)))
            }.frame(minWidth: 33)
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Label(workout.title, systemImage: workout.activity.symbol).font(.headline)
                    Spacer(minLength: 5)
                    Image(systemName: "chevron.right").font(.caption2.bold()).foregroundStyle(Brand.secondary)
                }
                Text([duration(workout.duration), workout.distanceLabel, workout.energyLabel].compactMap { $0 }
                    .joined(separator: " · ")).font(.footnote).foregroundStyle(Brand.secondary)
                Label("Apple Health · \(workout.source)", systemImage: "heart.fill")
                    .foregroundStyle(Brand.success).font(.caption.weight(.medium))
            }
        }
        .multilineTextAlignment(.leading).padding(.vertical, 14)
        .contentShape(Rectangle())
    }
}

private extension HealthWorkout {
    var distanceLabel: String? {
        guard let meters = distanceMeters, meters.isFinite, meters > 0 else { return nil }
        let length = Measurement(value: meters, unit: UnitLength.meters)
        let scale = Locale.current.measurementSystem
        let converted = length.converted(to: scale == .us || scale == .uk ? .miles : .kilometers)
        return converted.formatted(.measurement(width: .abbreviated, usage: .asProvided,
                                                numberFormatStyle: .number.precision(.fractionLength(0...2))))
    }

    var energyLabel: String? {
        guard let kcal = kilocalories, kcal.isFinite, kcal > 0 else { return nil }
        return kcal.formatted(.number.precision(.fractionLength(0))) + " kcal"
    }
}

struct HealthWorkoutDetail: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let workout: HealthWorkout

    var body: some View {
        NavigationStack {
            Form {
                Section("Apple Health") {
                    LabeledContent("Recorded by", value: workout.source)
                        .accessibilityIdentifier("healthSource")
                        .accessibilityValue(workout.source)
                    LabeledContent("Started", value: workout.startedAt.formatted(date: .abbreviated, time: .shortened))
                        .accessibilityIdentifier("healthStartedDate")
                        .accessibilityValue(workout.startedAt.formatted(date: .abbreviated, time: .shortened))
                    LabeledContent("Ended", value: workout.endedAt.formatted(date: .abbreviated, time: .shortened))
                    LabeledContent("Active time", value: duration(workout.duration))
                    if let distance = workout.distanceLabel { LabeledContent("Distance", value: distance) }
                    if let energy = workout.energyLabel { LabeledContent("Active energy", value: energy) }
                }
                if store.log.health?.useForRecovery == true, !workout.activity.muscles.isEmpty {
                    Section("Recovery estimate") {
                        Text(workout.activity.muscles.map(\.rawValue).joined(separator: " · "))
                        Text("This activity contributes to the training estimate for up to 48 hours.")
                            .font(.footnote).foregroundStyle(Brand.secondary)
                    }
                }
                Text("To change or delete this workout, open Apple Health or the app that recorded it.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
            }
            .formSurface()
            .navigationTitle(workout.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}

private struct JournalEntry: View {
    @Environment(\.dynamicTypeSize) private var type
    let session: TrainingSession

    var body: some View {
        let count = session.workingSets.count
        HStack(alignment: .top, spacing: 13) {
            VStack(spacing: 2) {
                Text(session.startedAt.formatted(.dateTime.day(.twoDigits))).font(.title3.bold().monospacedDigit())
                IndexLabel(session.startedAt.formatted(.dateTime.weekday(.abbreviated)))
            }.frame(minWidth: 33)
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(session.plan.split.rawValue).font(.headline)
                    Spacer(minLength: 5)
                    Image(systemName: "chevron.right").font(.caption2.bold()).foregroundStyle(Brand.secondary)
                }
                Text("\(session.plan.gym.name) · \(duration(session.elapsed)) · \(count) \(count == 1 ? "work set" : "work sets")")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                SessionTrace(session: session).padding(.vertical, 3)
                let lifts = session.plan.lifts.filter { lift in session.completed.contains { $0.exercise == lift.exercise } }
                Text(lifts.map(\.exercise.title).joined(separator: " · "))
                    .lineLimit(type.isAccessibilitySize ? nil : 2)
                    .font(.footnote).foregroundStyle(Brand.secondary)
            }
        }
        .multilineTextAlignment(.leading).padding(.vertical, 14)
        .contentShape(Rectangle())
    }
}

private struct SessionDetail: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    @State private var preview: MovementRoutine?
    @State private var savingRoutine = false
    let session: TrainingSession
    let onReplay: () -> Void

    private var performedExercises: [Exercise] {
        session.plan.lifts
            .filter { lift in session.workingSets.contains { $0.exercise == lift.exercise } }
            .map(\.exercise)
    }

    var body: some View {
        NavigationStack {
            TrainingPage {
                Text(session.startedAt.formatted(date: .abbreviated, time: .shortened))
                    .font(.footnote).foregroundStyle(Brand.secondary)
                Text("\(session.plan.gym.name) · \(duration(session.elapsed)) · \(session.workingSets.count) \(session.workingSets.count == 1 ? "work set" : "work sets")")
                    .font(.subheadline.weight(.medium))
                if store.log.health?.saved.contains(session.id) == true {
                    Label("Sent to Apple Health", systemImage: "heart.fill")
                        .foregroundStyle(Brand.accent).font(.footnote.weight(.semibold))
                        .accessibilityIdentifier("healthDelivered")
                } else if store.log.health?.pending.contains(session.id) == true {
                    HealthButton()
                }
                ForEach(session.plan.lifts) { lift in
                    let logged = session.completed.filter { $0.exercise == lift.exercise }
                    if !logged.isEmpty {
                        Rule()
                        HStack(spacing: 8) {
                            SectionHeading(lift.exercise.title + (lift.exercise.perHand ? " · each" : ""))
                            Spacer(minLength: 0)
                            WatchExerciseButton(exercise: lift.exercise, compact: true) {
                                preview = MovementRoutine(exercise: lift.exercise)
                            }
                        }
                        SetDiagram(sets: logged.map(\.actual), unit: session.plan.gym.unit,
                                   tint: Brand.color(for: lift.exercise.muscle.group),
                                   exercise: lift.exercise)
                        if lift.exercise.allowsAddedWeight {
                            let summary = logged.map { set in
                                "\(lift.exercise.loadDisplay(set.actual.load, unit: session.plan.gym.unit)) × \(set.actual.reps)"
                            }.joined(separator: " · ")
                            Text(summary)
                                .font(.footnote.monospacedDigit())
                                .foregroundStyle(Brand.secondary)
                                .accessibilityIdentifier("journalAddedLoad.\(lift.exercise.rawValue)")
                        }
                        if logged.contains(where: { $0.repsInReserve != nil }) {
                            let effort = logged.map { $0.repsInReserve.map { $0 == 4 ? "4+" : String($0) } ?? "–" }
                            Text("Reps in reserve · " + effort.joined(separator: " / "))
                                .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                        }
                    }
                }
                if let gym = store.log.gym, store.log.active == nil {
                    let draft = SessionReplay(session: session, gym: gym, preferences: store.log.preferences)
                    Rule()
                    Text("On Today you can review the lifts and weights for \(gym.name) before you start.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                    if !draft.skipped.isEmpty {
                        Text("Skipped for this gym or your preferences · " + draft.skipped.map(\.title).joined(separator: ", "))
                            .font(.footnote).foregroundStyle(Brand.caution)
                    }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let gym = store.log.gym {
                    let draft = SessionReplay(session: session, gym: gym, preferences: store.log.preferences)
                    ActionBar {
                        if store.log.active != nil {
                            Text("Workout in progress")
                        } else if draft.exercises.isEmpty {
                            Text("No lifts fit this gym")
                        } else {
                            Text("\(draft.exercises.count) \(draft.exercises.count == 1 ? "lift" : "lifts") for \(gym.name)")
                        }
                    } action: {
                        let buttons = type.isAccessibilitySize
                            ? AnyLayout(VStackLayout(alignment: .trailing, spacing: 8))
                            : AnyLayout(HStackLayout(spacing: 8))
                        buttons {
                            Button {
                                savingRoutine = true
                            } label: {
                                Text("Save routine")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.accent)
                                    .padding(.horizontal, 12)
                                    .frame(minHeight: 44)
                                    .background(Brand.surface, in: Plate(cut: 6))
                                    .overlay(Plate(cut: 6).stroke(Brand.separator, lineWidth: 1))
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .disabled(performedExercises.isEmpty)
                            .opacity(performedExercises.isEmpty ? 0.5 : 1)
                            .accessibilityIdentifier("saveJournalRoutine")
                            Button("Use again") {
                                if store.replay(session) {
                                    dismiss()
                                    onReplay()
                                }
                            }
                            .disabled(store.log.active != nil || draft.exercises.isEmpty)
                            .accessibilityIdentifier("useAgain")
                        }
                    }
                }
            }
            .navigationTitle(session.plan.split.rawValue)
            .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
            .sheet(isPresented: $savingRoutine) {
                SaveRoutineSheet(
                    initialName: "\(session.plan.split.rawValue) routine",
                    lifts: performedExercises,
                    initialPinned: []
                ) { name, pinned, mode in
                    store.saveSessionAsRoutine(session, name: name, pinned: pinned, defaultMode: mode)
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}

func duration(_ seconds: TimeInterval) -> String {
    guard seconds.isFinite, seconds >= 60 else { return "<1 min" }
    let minutes = Int(min(1e12, seconds / 60))
    if minutes < 60 { return "\(minutes) min" }
    return minutes % 60 == 0 ? "\(minutes / 60) hr" : "\(minutes / 60)h \(minutes % 60)m"
}

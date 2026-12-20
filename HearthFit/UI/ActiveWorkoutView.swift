import SwiftUI

struct ActiveWorkoutView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let session: TrainingSession
    @State private var confirmEnd = false
    @State private var editing = false
    @State private var showingPlan = false
    @State private var preview: MovementRoutine?
    @State private var previewPlayback: MovementPlaybackState?
    @State private var pendingPlayback: MovementPlaybackState?
    @State private var adjustment: Adjustment?

    private struct Adjustment {
        let position: SetPosition
        var set: SetTarget
    }

    private func target(_ position: SetPosition) -> SetTarget {
        if let adjustment, adjustment.position == position { return adjustment.set }
        return session.plan.lifts[position.lift].sets[position.set]
    }

    var body: some View {
        ScrollViewReader { scroll in
            workout
                .onChange(of: session.next?.lift) { _, _ in
                    withAnimation(reduceMotion ? nil : .easeOut(duration: 0.22)) {
                        scroll.scrollTo("activeTop", anchor: .top)
                    }
                }
        }
    }

    private var workout: some View {
        TrainingPage(spacing: 10) { columns in
            controls.id("activeTop")
            progress
            if store.fitnessReminder && session.completed.isEmpty {
                Label("Start Strength Training in Fitness or Workout on your Apple Watch.", systemImage: "applewatch")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.accent)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("fitnessReminder")
            }
            if let position = session.next {
                let lift = session.plan.lifts[position.lift]
                let set = target(position)
                columns {
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            IndexLabel(String(format: "%02d", position.lift + 1), tint: Brand.color(for: lift.exercise.muscle.group))
                            VStack(alignment: .leading, spacing: 3) {
                                Text(lift.exercise.title).font(.title2.bold()).tracking(-0.6)
                                    .accessibilityAddTraits(.isHeader)
                                Text(lift.exercise.equipmentLabel + " · " + lift.exercise.muscle.rawValue)
                                    .font(.footnote).foregroundStyle(Brand.secondary)
                            }
                            Spacer(minLength: 0)
                        }
                        if let roundLabel = session.plan.supersetRoundLabel(at: position) {
                            let partnerTitle = session.plan.supersetPartner(of: position.lift)
                                .map { session.plan.lifts[$0].exercise.title }
                            HStack(spacing: 6) {
                                Image(systemName: "link")
                                    .font(.caption.bold())
                                    .accessibilityHidden(true)
                                Text(partnerTitle.map { "\(roundLabel) · with \($0)" } ?? roundLabel)
                                    .font(.caption.weight(.semibold))
                            }
                            .foregroundStyle(Brand.onAccent)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(Brand.accent, in: Plate(cut: 5))
                            .accessibilityElement(children: .combine)
                            .accessibilityAddTraits(.isStaticText)
                            .accessibilityIdentifier("supersetRoundBadge")
                        }
                        ActiveMovement(
                            exercise: lift.exercise,
                            covered: preview != nil || editing || confirmEnd || showingPlan,
                            syncedPlayback: $pendingPlayback
                        ) { playback in
                            let plan = session.plan
                            previewPlayback = playback
                            preview = MovementRoutine(lifts: plan.lifts, split: plan.split, minutes: plan.minutes,
                                                      focus: lift.exercise, restUntil: session.restUntil, unit: plan.gym.unit)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    VStack(alignment: .leading, spacing: 10) {
                        if let difference = session.changePerSide(to: set.load) {
                            LoadChange(delta: difference, unit: session.plan.gym.unit, first: loggedSets(for: lift).isEmpty)
                        }
                        entry(lift, set, position)
                        if let last = store.log.previousWorkSet(for: session) {
                            previous(last, set, position)
                        }
                        Rule()
                        SetDiagram(sets: actuals(lift, position), unit: session.plan.gym.unit,
                                   completed: loggedSets(for: lift).count, active: true,
                                   tint: Brand.color(for: lift.exercise.muscle.group),
                                   exercise: lift.exercise)
                        Rule()
                        if let nextLift = nextDifferentLift(after: position) {
                            Label("Next lift · \(nextLift.title)", systemImage: "arrow.turn.down.right")
                                .font(.footnote).foregroundStyle(Brand.secondary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                completion
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            ActionBar {
                if let until = session.restUntil {
                    RestTimer(until: until) { store.save { $0.skipRest() } }
                } else if let position = session.next {
                    let lift = session.plan.lifts[position.lift]
                    let next = target(position)
                    Text(next.description(for: lift.exercise, unit: session.plan.gym.unit))
                        .monospacedDigit()
                        .accessibilityIdentifier("currentTarget")
                } else {
                    Text(session.plan.gym.name).font(.footnote)
                }
            } action: {
                if let position = session.next {
                    let lift = session.plan.lifts[position.lift]
                    let set = target(position)
                    Button {
                        store.save { try $0.record(position, load: set.load, reps: set.reps) }
                    } label: {
                        Label("Log set", systemImage: "checkmark")
                            .frame(minWidth: 100)
                    }
                    .accessibilityValue(set.description(for: lift.exercise, unit: session.plan.gym.unit))
                    .accessibilityIdentifier("logSet")
                } else {
                    Button("Finish workout") { store.end() }
                        .accessibilityIdentifier("finish")
                }
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.28), value: session.next == nil)
        .fullScreenCover(item: $preview) { routine in
            RoutinePreview(routine: routine, initialPlayback: previewPlayback, onClose: { state in
                previewPlayback = nil
                if let position = session.next, state.exercise == session.plan.lifts[position.lift].exercise {
                    pendingPlayback = state
                }
            })
        }
        .sheet(isPresented: $showingPlan) {
            ActivePlanSheet()
        }
        .onChange(of: session.next) { _, _ in adjustment = nil }
        .sensoryFeedback(.success, trigger: session.completed.count) { previous, current in current > previous }
        .confirmationDialog("End workout?", isPresented: $confirmEnd, titleVisibility: .visible) {
            if session.completed.isEmpty {
                Button("Discard empty workout", role: .destructive) { store.end() }
            } else {
                Button("Save logged sets") { store.end() }
            }
            Button("Keep training", role: .cancel) {}
        } message: {
            Text(endMessage)
        }
    }

    private var endMessage: String {
        let text = session.completed.isEmpty ? "No sets have been logged." : "Keep your completed sets and skip the rest."
        return store.fitnessReminder ? text + " If you started a Fitness workout, end it there too." : text
    }

    private var completion: some View {
        VStack(alignment: .leading, spacing: 15) {
            Label("All sets logged", systemImage: "checkmark.circle.fill")
                .font(.title2.bold()).foregroundStyle(Brand.success)
            SessionTrace(session: session).frame(maxWidth: 290)
                .transition(reduceMotion ? .identity : .scale(scale: 0.85, anchor: .leading).combined(with: .opacity))
            let count = session.plan.lifts.count
            Text("\(session.workingSets.count) working sets · \(count) \(count == 1 ? "exercise" : "exercises")")
                .font(.subheadline).foregroundStyle(Brand.secondary)
            if session.plan.isReplay != true, session.plan.split.method == store.log.method,
               store.log.method.days.count > 1 {
                Label("Up next · \(store.log.method.after(session.plan.split).shortTitle)", systemImage: "arrow.right")
                    .font(.subheadline.weight(.medium)).foregroundStyle(Brand.accent)
            }
            if store.fitnessReminder {
                Label("End your Fitness workout, then rate the session in Journal.", systemImage: "applewatch")
                    .font(.subheadline.weight(.medium)).foregroundStyle(Brand.accent)
            }
            Text("Rate lifts for future workouts. Tap again to clear.")
                .font(.footnote).foregroundStyle(Brand.secondary)
            ForEach(session.plan.lifts) { lift in
                Rule()
                let layout = type.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                    : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(lift.exercise.title).font(.subheadline.weight(.semibold))
                        Text("\(lift.workingSets) sets").font(.footnote).foregroundStyle(Brand.secondary)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    RatingControls(exercise: lift.exercise,
                                   current: store.log.preferences[lift.exercise] ?? .neutral) { preference in
                        store.setPreference(preference, for: lift.exercise, keepOrder: true)
                    }
                }
            }
        }.padding(.top, 15)
    }

    private var controls: some View {
        let layout = type.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
            : AnyLayout(HStackLayout(spacing: 9))
        return layout {
            HStack(spacing: 8) {
                Image("HearthMark").resizable().scaledToFit().frame(width: 22, height: 22)
                    .foregroundStyle(Brand.accent).accessibilityHidden(true)
                Text(session.plan.split.rawValue).font(.subheadline.weight(.semibold))
                if type.isAccessibilitySize { Spacer(minLength: 0) }
            }
            HStack(spacing: 9) {
                Text("\(session.completed.count) of \(session.plan.totalSets) sets")
                    .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                    .contentTransition(reduceMotion ? .identity : .numericText())
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.2), value: session.completed.count)
                    .accessibilityIdentifier("sessionProgress")
                Spacer(minLength: 0)
                if !session.completed.isEmpty {
                    Button { store.save { try $0.undo() } } label: {
                        Image(systemName: "arrow.uturn.backward")
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }.accessibilityLabel("Undo last set")
                }
                if session.next != nil {
                    Button { showingPlan = true } label: {
                        Text("Plan")
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.accent)
                    .accessibilityIdentifier("activePlanEditor")
                    Button { confirmEnd = true } label: {
                        Text("End")
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .font(.subheadline.weight(.semibold))
                    .accessibilityIdentifier("end")
                }
            }
        }.frame(minHeight: 44)
    }

    private var progress: some View {
        HStack(spacing: 6) {
            ForEach(Array(session.plan.lifts.enumerated()), id: \.element.id) { _, lift in
                let logged = loggedSets(for: lift).count
                Plate(cut: 2).fill(Brand.separator)
                    .overlay(alignment: .leading) {
                        Plate(cut: 2).fill(Brand.color(for: lift.exercise.muscle.group))
                            .scaleEffect(x: CGFloat(logged) / CGFloat(max(1, lift.sets.count)), y: 1, anchor: .leading)
                            .animation(reduceMotion ? nil : .spring(duration: 0.34, bounce: 0.08), value: logged)
                    }
                    .frame(height: 5)
            }
        }
        .padding(.top, -7)
        .accessibilityHidden(true)
    }

    private func loggedSets(for lift: PlannedLift) -> [LoggedSet] {
        session.completed.filter { $0.exercise == lift.exercise }
    }

    private func nextDifferentLift(after position: SetPosition) -> Exercise? {
        let slots = session.plan.orderedSetSlots()
        let start = session.completed.count + 1
        guard start < slots.count else { return nil }
        let current = session.plan.lifts[position.lift].exercise
        return slots[start...].map { session.plan.lifts[$0.lift].exercise }.first { $0 != current }
    }

    private func actuals(_ lift: PlannedLift, _ position: SetPosition) -> [SetTarget] {
        let completedForLift = loggedSets(for: lift)
        return lift.sets.indices.map { i in
            if i < completedForLift.count { return completedForLift[i].actual }
            return i == position.set ? target(position) : lift.sets[i]
        }
    }

    private func previous(_ last: PriorSet, _ set: SetTarget, _ position: SetPosition) -> some View {
        let date = last.date.formatted(.dateTime.month(.abbreviated).day())
        let exercise = session.plan.lifts[position.lift].exercise
        let value = last.target.description(for: exercise, unit: last.unit)
        return HStack(spacing: 12) {
            Label("Last time · \(date) · \(value)", systemImage: "clock.arrow.circlepath")
                .font(.footnote.monospacedDigit()).foregroundStyle(Brand.secondary)
                .accessibilityIdentifier("lastTime")
            Spacer(minLength: 0)
            if last.canMatch && set != last.target {
                Button {
                    adjustment = Adjustment(position: position, set: last.target)
                } label: {
                    Text("Match")
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .font(.footnote.weight(.semibold))
                .foregroundStyle(Brand.accent)
                .accessibilityHint("Use the previous weight and reps without logging the set")
                .accessibilityIdentifier("matchPrevious")
            }
        }.frame(minHeight: 44)
    }

    private func entry(_ lift: PlannedLift, _ set: SetTarget, _ position: SetPosition) -> some View {
        let label = set.isWarmup ? "Warm-up \(position.set + 1) of \(lift.warmups)"
            : "Work set \(position.set + 1 - lift.warmups) of \(lift.workingSets)"
        return VStack(alignment: .leading, spacing: 0) {
            let layout = type.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 5))
                : AnyLayout(HStackLayout(spacing: 8))
            layout {
                Text(label).font(.subheadline.weight(.semibold)).foregroundStyle(Brand.accent)
                if !type.isAccessibilitySize { Spacer() }
                Button { editing = true } label: {
                    Label("Edit or add effort", systemImage: "pencil")
                        .font(.footnote.weight(.medium))
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("editSet")
                .sheet(isPresented: $editing) {
                    EditSetView(session: session, position: position, target: set)
                }
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { steppers(lift, set, position) }
                VStack(spacing: 8) { steppers(lift, set, position) }
            }
        }.padding(.bottom, 6)
    }

    @ViewBuilder
    private func steppers(_ lift: PlannedLift, _ set: SetTarget, _ position: SetPosition) -> some View {
        let gym = session.plan.gym
        if let range = gym.range(for: lift.exercise) {
            let index = range.index(atOrBelow: set.load)
            QuickAdjustment(label: "weight", amount: set.load.loadLabel, unit: gym.unit.rawValue,
                            canLower: index > 0, canRaise: index < range.lastIndex) { delta in
                var updated = set
                updated.load = range.load(at: index + delta)
                adjustment = Adjustment(position: position, set: updated)
            }
        } else if lift.exercise.allowsAddedWeight {
            let step = gym.addedWeightStep
            let display = lift.exercise.loadDisplay(set.load, unit: gym.unit)
            QuickAdjustment(label: "weight",
                            amount: set.load == 0 ? "BW" : "+\(set.load.loadLabel)",
                            unit: set.load == 0 ? "bodyweight" : "\(gym.unit.rawValue) added",
                            canLower: set.load > 1e-7,
                            canRaise: set.load + step <= gym.addedWeightMaximum + 1e-7,
                            accessibilityValue: display) { delta in
                var updated = set
                let next = ((set.load / step).rounded() + Double(delta)) * step
                updated.load = min(gym.addedWeightMaximum, max(0, next))
                adjustment = Adjustment(position: position, set: updated)
            }
        }
        QuickAdjustment(label: "reps", amount: String(set.reps), unit: set.reps == 1 ? "rep" : "reps",
                        canLower: set.reps > 1, canRaise: set.reps < 999) { delta in
            var updated = set
            updated.reps += delta
            adjustment = Adjustment(position: position, set: updated)
        }
    }
}

private struct QuickAdjustment: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let label: String
    let amount: String
    let unit: String
    let canLower: Bool
    let canRaise: Bool
    var accessibilityValue: String? = nil
    let change: (Int) -> Void

    var body: some View {
        HStack(spacing: 0) {
            control(-1).disabled(!canLower)
            VStack(spacing: 0) {
                Text(amount).font(.title2.weight(.semibold).monospacedDigit())
                    .contentTransition(reduceMotion ? .identity : .numericText(value: amount.number ?? 0))
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.19), value: amount)
                Text(unit).font(.caption).foregroundStyle(Brand.secondary)
            }.fixedSize(horizontal: true, vertical: false)
                .frame(maxWidth: .infinity, minHeight: 58)
                .accessibilityElement(children: .combine)
                .accessibilityValue(accessibilityValue ?? "\(amount) \(unit)")
            control(1).disabled(!canRaise)
        }
        .background(Brand.surface, in: Plate(cut: 8))
        .overlay { Plate(cut: 8).stroke(Brand.separator, lineWidth: 0.7) }
    }

    private func control(_ delta: Int) -> some View {
        let action = delta < 0 ? "Decrease" : "Increase"
        return Button { change(delta) } label: {
            Image(systemName: delta < 0 ? "minus" : "plus")
                .font(.subheadline.bold()).foregroundStyle(Brand.accent)
                .frame(width: 44, height: 52).contentShape(Rectangle())
        }
        .accessibilityLabel(action + " " + label)
        .accessibilityIdentifier(action.lowercased() + "." + label)
        .opacity((delta < 0 ? canLower : canRaise) ? 1 : 0.38)
    }
}

private struct LoadChange: View {
    let delta: Double
    let unit: WeightUnit
    let first: Bool

    var body: some View {
        Text(cue).font(.subheadline.weight(.semibold).monospacedDigit())
            .foregroundStyle(Brand.accent)
            .accessibilityIdentifier("barChange")
    }

    private var cue: String {
        if abs(delta) < 1e-7 { return first ? "Start with the empty bar" : "Keep the same weight" }
        let amount = abs(delta).formatted(.number.grouping(.never).precision(.fractionLength(0...3)))
        return "\(delta > 0 ? "Add" : "Remove") \(amount) \(unit.rawValue) per side"
    }
}

private struct RestTimer: View {
    let until: Date
    let skip: () -> Void

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let raw = until.timeIntervalSince(context.date)
            let remaining = Int(ceil(raw.isFinite ? min(max(0, raw), 86_400) : 0))
            if remaining > 0 {
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        IndexLabel("Rest")
                        Text(String(format: "%d:%02d", remaining / 60, remaining % 60))
                            .font(.headline.monospacedDigit()).foregroundStyle(Brand.accent)
                            .accessibilityIdentifier("restTime")
                    }
                    Button(action: skip) {
                        Text("Skip")
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .font(.footnote.weight(.medium))
                    .accessibilityIdentifier("skipRest")
                }
            } else {
                Label("Rest complete", systemImage: "checkmark").font(.footnote)
            }
        }
    }
}

private struct EditSetView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let session: TrainingSession
    let position: SetPosition
    @State private var load: String
    @State private var reps: String
    @State private var effort: Int?

    init(session: TrainingSession, position: SetPosition, target: SetTarget) {
        self.session = session
        self.position = position
        _load = State(initialValue: target.load.loadLabel)
        _reps = State(initialValue: String(target.reps))
    }

    private var exercise: Exercise { session.plan.lifts[position.lift].exercise }
    private var gym: Gym { session.plan.gym }
    private var range: LoadRange? { gym.range(for: exercise) }
    private var valid: Bool {
        (1...999).contains(Int(reps) ?? 0) && (range?.contains(load.number ?? -1) ?? true)
    }

    var body: some View {
        NavigationStack {
            Form {
                if let range {
                    Section("Weight") {
                        WeightInput(input: $load, range: range, unit: gym.unit, exercise: exercise)
                    }
                }
                Section("Reps") {
                    HStack {
                        TextField("Reps", text: $reps).numberInput(fractional: false)
                            .font(.title2.weight(.semibold).monospacedDigit())
                        Stepper("Reps", value: Binding(get: { Int(reps) ?? 1 }, set: { reps = String($0) }), in: 1...999)
                            .labelsHidden()
                    }
                }
                Section {
                    Picker("Reps in reserve", selection: $effort) {
                        Text("–").tag(nil as Int?)
                        ForEach(0...4, id: \.self) { count in
                            Text(count == 4 ? "4+" : String(count)).tag(count as Int?)
                        }
                    }.pickerStyle(.segmented)
                } header: {
                    Text("Reps in reserve · Optional")
                } footer: {
                    Text("How many more reps could you have done?")
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Edit set")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Log set") {
                        guard valid, let count = Int(reps) else { return }
                        if store.save({ try $0.record(position, load: load.number ?? 0, reps: count, effort: effort) }) {
                            dismiss()
                        }
                    }.disabled(!valid).accessibilityIdentifier("logEditedSet")
                }
            }
        }
    }
}

extension SetTarget {
    func description(unit: WeightUnit) -> String {
        load > 0 ? "\(load.loadLabel) \(unit.rawValue) × \(reps)" : "\(reps) \(reps == 1 ? "rep" : "reps")"
    }

    func description(for exercise: Exercise, unit: WeightUnit) -> String {
        if exercise.allowsAddedWeight {
            return "\(exercise.loadDisplay(load, unit: unit)) × \(reps)"
        }
        return description(unit: unit)
    }
}

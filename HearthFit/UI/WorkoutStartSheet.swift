import SwiftUI

struct WorkoutStartSheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(HealthV5Store.self) private var health
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    let gym: Gym

    var body: some View {
        NavigationStack {
            Group {
                if let title = store.plannedWorkoutTitle(for: health) {
                    WorkoutConfirmation(gym: gym, title: title, choice: .draft)
                } else {
                    quickStart
                }
            }
            .navigationTitle("Start workout")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .presentationDetents(type.isAccessibilitySize ? [.large] : [.fraction(0.66), .large])
        .presentationDragIndicator(.visible)
        .onAppear { store.beginDraftSheet() }
        .onDisappear { store.endDraftSheet() }
    }

    private var quickStart: some View {
        List {
            Section {
                let fallback = store.exercises.isEmpty ? store.fullBodyPlanner?.exercises() ?? [] : []
                NavigationLink {
                    if store.exercises.isEmpty {
                        WorkoutConfirmation(gym: gym, title: Split.full.rawValue, choice: .fullBody(fallback))
                    } else {
                        WorkoutConfirmation(gym: gym, title: store.activeRoutineName ?? store.split.rawValue, choice: .draft)
                    }
                } label: {
                    Label("Recommended", systemImage: "sparkles")
                }
                .disabled(store.exercises.isEmpty && fallback.isEmpty)
                .accessibilityIdentifier("workoutStart.recommended")
                NavigationLink {
                    WorkoutConfirmation(gym: gym, title: "Empty workout", choice: .empty)
                } label: {
                    Label("Empty workout", systemImage: "plus")
                }
                .accessibilityIdentifier("workoutStart.empty")
            }
            .listRowBackground(Brand.surface)

            if !store.log.history.isEmpty {
                Section("Recent workouts") {
                    ForEach(store.log.history.prefix(3)) { session in
                        let replay = SessionReplay(session: session, gym: gym, preferences: store.log.preferences)
                        NavigationLink {
                            WorkoutConfirmation(gym: gym, title: session.plan.split.rawValue, choice: .recent(session, replay))
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(session.plan.split.rawValue).font(.headline)
                                Text(session.startedAt.formatted(date: .abbreviated, time: .shortened))
                                    .font(.subheadline).foregroundStyle(Brand.secondary)
                                if replay.exercises.isEmpty {
                                    Text("No exercises available at this gym.").font(.footnote)
                                }
                            }
                        }
                        .disabled(replay.exercises.isEmpty)
                        .accessibilityIdentifier("workoutStart.recent.\(session.id)")
                    }
                }
                .listRowBackground(Brand.surface)
            }
        }
        .formSurface()
    }
}

private struct WorkoutConfirmation: View {
    enum Choice {
        case draft
        case empty
        case fullBody([Exercise])
        case recent(TrainingSession, SessionReplay)
    }

    @Environment(WorkoutStore.self) private var store
    let gym: Gym
    let title: String
    let choice: Choice
    @State private var selected: [Exercise] = []
    @State private var editingExercises = false
    @State private var weights: [Exercise: String] = [:]

    private var exercises: [Exercise] {
        switch choice {
        case .draft: store.exercises
        case .recent(_, let replay): replay.exercises
        case .fullBody(let lifts): lifts
        case .empty: selected
        }
    }

    private func load(for lift: Exercise) -> Double? {
        switch choice {
        case .draft: store.proposedLoad(for: lift)
        case .recent(_, let replay): replay.loads[lift]
        case .fullBody, .empty: nil
        }
    }

    private var ready: Bool {
        store.log.active == nil && gym == store.log.gym && !exercises.isEmpty && exercises.allSatisfy { lift in
            guard let range = gym.range(for: lift) else { return true }
            guard let value = load(for: lift) ?? weights[lift]?.number else { return false }
            return range.contains(value)
        }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Text(gym.name).foregroundStyle(Brand.secondary)
                if store.activeDayPlanOverride != nil {
                    Text("Starting replaces today’s \(store.activeDayPlanOverride == .cardio ? "cardio" : "rest") plan.")
                        .font(.subheadline).foregroundStyle(Brand.secondary)
                }
                if case .recent(_, let replay) = choice, !replay.skipped.isEmpty {
                    Text("Unavailable at this gym: " + replay.skipped.map(\.title).joined(separator: ", "))
                        .font(.subheadline).foregroundStyle(Brand.secondary)
                }
                ForEach(exercises) { lift in
                    Rule()
                    VStack(alignment: .leading, spacing: 5) {
                        Text(lift.title).font(.headline)
                        if let value = load(for: lift) {
                            Text("\(value.loadLabel) \(gym.unit.rawValue)\(lift.perHand ? " each" : "")")
                                .foregroundStyle(Brand.secondary)
                        } else if let range = gym.range(for: lift) {
                            WeightInput(input: Binding(
                                get: { weights[lift] ?? "" },
                                set: { weights[lift] = $0 }
                            ), range: range, unit: gym.unit, exercise: lift)
                        }
                    }
                }
                if case .empty = choice {
                    Button { editingExercises = true } label: {
                        Label("Add exercises", systemImage: "plus").frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("workoutStart.add")
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(20)
        }
        .scrollDismissesKeyboard(.interactively)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            Button(action: start) {
                Text("Start").frame(maxWidth: .infinity, minHeight: 50)
            }
            .buttonStyle(MainActionStyle())
            .disabled(!ready)
            .accessibilityIdentifier("workoutStart.confirm")
            .padding(.horizontal, 20).padding(.vertical, 8)
            .background(Brand.canvas)
        }
        .background(Brand.canvas)
        .sheet(isPresented: $editingExercises) {
            AddExerciseSheet(
                exercises: store.fullBodyPlanner?.candidates ?? [],
                selected: Set(selected), gym: gym, light: false,
                onAdd: { selected.append($0) },
                onRemove: { lift in selected.removeAll { $0 == lift } }
            )
        }
    }

    private func start() {
        guard ready else { return }
        let entered = weights.filter { exercises.contains($0.key) }.compactMapValues(\.number)
        if store.activeDayPlanOverride != nil, !store.clearDayPlanOverride() { return }
        switch choice {
        case .draft:
            store.useWeights(entered)
            store.start()
        case .recent(let session, _):
            guard store.replay(session) else { return }
            store.useWeights(entered)
            store.start()
        case .empty, .fullBody:
            store.startCustomWorkout(exercises, weights: entered)
        }
    }
}

#if DEBUG && targetEnvironment(simulator)
extension TrainingLog {
    mutating func addWorkoutStartHistory(gym: Gym) throws {
        let workouts: [(Split, Exercise)] = [(.upper, .pushUp), (.full, .crunch), (.push, .pushUp), (.legs, .squat)]
        for (index, workout) in workouts.enumerated() {
            let date = Calendar.current.date(byAdding: .day, value: index - workouts.count, to: Date.now)!
            let lift = try PlannedLift.build(workout.1, in: gym, topLoad: nil, light: false)
            try begin(WorkoutPlan(gym: gym, split: workout.0, minutes: 30, lifts: [lift], isCustom: true), at: date)
            if let next = active?.next {
                try record(next, load: 0, reps: 10, at: date.addingTimeInterval(30))
            }
            try end(at: date.addingTimeInterval(180))
        }
    }
}
#endif

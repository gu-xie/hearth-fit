import SwiftUI

struct WorkoutSummarySheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @State private var exporting = false
    @State private var savingRoutine = false
    @State private var ratingWorkout = false
    @State private var feelDismissed = false
    let session: TrainingSession

    private var liveSession: TrainingSession {
        store.displayLog.history.first { $0.id == session.id } ?? session
    }

    private var performedExercises: [Exercise] {
        liveSession.plan.lifts
            .filter { lift in liveSession.workingSets.contains { $0.exercise == lift.exercise } }
            .map(\.exercise)
    }

    private var reviewMuscles: [Muscle] {
        let source = performedExercises.isEmpty
            ? liveSession.plan.lifts
                .filter { lift in liveSession.completed.contains { $0.exercise == lift.exercise } }
                .map(\.exercise)
            : performedExercises
        var seen: Set<Muscle> = []
        return source.map(\.muscle).filter { seen.insert($0).inserted }
    }

    private var headerSubtitle: String {
        "\(liveSession.startedAt.formatted(.dateTime.month(.abbreviated).day())) · \(duration(liveSession.elapsed))"
    }

    @ViewBuilder private var saveRoutineButton: some View {
        if !performedExercises.isEmpty {
            Button { savingRoutine = true } label: {
                Label("Save routine", systemImage: "bookmark")
                    .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
            }
            .accessibilityIdentifier("saveSummaryRoutine")
        }
    }

    var body: some View {
        let current = liveSession
        NavigationStack {
            TrainingPage(spacing: 12) { _ in
                HStack {
                    Label("Workout saved", systemImage: "checkmark.circle.fill")
                        .foregroundStyle(Brand.success).font(.headline)
                    Spacer()
                    LiveCoachButton(recap: current.plan.split)
                    Button { exporting = true } label: {
                        Image(systemName: "ellipsis").font(.title3.bold())
                            .frame(width: 44, height: 44).contentShape(Rectangle())
                    }
                    .accessibilityLabel("Share workout")
                    .accessibilityIdentifier("shareSummary")
                }
                VStack(alignment: .leading, spacing: 4) {
                    Text(current.plan.split.rawValue)
                        .font(.largeTitle.bold()).tracking(-0.8)
                        .accessibilityAddTraits(.isHeader)
                    Text("\(current.plan.gym.name) · \(headerSubtitle)")
                        .font(.subheadline.monospacedDigit())
                        .foregroundStyle(Brand.secondary)
                }

                if !current.workingSets.isEmpty {
                    SessionRecapCard(session: current, recap: store.recap(for: current))
                } else {
                    VStack(alignment: .leading, spacing: 6) {
                        IndexLabel("Warm-up sets saved", tint: Brand.accent)
                        Text("You logged \(current.completed.count) warm-up \(current.completed.count == 1 ? "set" : "sets") in \(current.plan.gym.name).")
                            .font(.subheadline)
                            .foregroundStyle(Brand.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .panel()
                }

                if let linked = store.healthMatches.linked[current.id],
                   let review = linked.review, current.review == nil {
                    WorkoutReviewView(target: .imported(linked.id), review: review, defaultMuscles: reviewMuscles)
                    saveRoutineButton
                } else if let review = current.review {
                    WorkoutReviewView(
                        target: .session(current.id),
                        review: review,
                        defaultMuscles: reviewMuscles,
                        autoRating: WorkoutAutoRater.rate(session: current)
                    )
                    saveRoutineButton
                } else {
                    let auto = WorkoutAutoRater.rate(session: current)
                    if !feelDismissed && !current.completed.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            HStack {
                                Text("How did it feel?")
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.text)
                                Spacer()
                                Text("Auto \(auto.effort)/10")
                                    .font(.footnote.weight(.medium))
                                    .foregroundStyle(Brand.secondary)
                                    .monospacedDigit()
                            }
                            HStack(spacing: 6) {
                                ForEach(SessionFeelAdjustment.allCases, id: \.self) { choice in
                                    Button {
                                        if let updated = WorkoutAutoRater.reviewForFeelAdjustment(choice, session: current) {
                                            _ = store.reviewSession(current.id, review: updated)
                                        }
                                        feelDismissed = true
                                    } label: {
                                        Text(choice.label)
                                            .font(.subheadline.weight(.semibold))
                                            .foregroundStyle(choice == .asRated ? Brand.onAccent : Brand.text)
                                            .frame(maxWidth: .infinity, minHeight: 44)
                                            .background(choice == .asRated ? Brand.accent : Brand.surface, in: Plate(cut: 6))
                                            .overlay(Plate(cut: 6).stroke(choice == .asRated ? Brand.accent : Brand.separator, lineWidth: 1))
                                            .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityIdentifier("summary.feel.\(choice.rawValue)")
                                }
                            }
                        }
                        .panel()
                        .accessibilityElement(children: .contain)
                        .accessibilityIdentifier("summary.feelRow")
                    }
                    let layout = type > .xLarge
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                        : AnyLayout(HStackLayout(spacing: 8))
                    layout {
                        Button { ratingWorkout = true } label: {
                            Label("Auto-rated · Edit", systemImage: "square.and.pencil")
                                .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                        }
                        .accessibilityIdentifier("review.open")
                        if type <= .xLarge { Spacer(minLength: 0) }
                        saveRoutineButton
                    }
                }

                let loggedLifts = current.plan.lifts.filter { lift in
                    current.completed.contains { $0.exercise == lift.exercise }
                }
                if !loggedLifts.isEmpty {
                    VStack(alignment: .leading, spacing: 8) {
                        SectionHeading("Rate lifts")
                        Text("Rate lifts for future workouts. Tap again to clear.")
                            .font(.footnote)
                            .foregroundStyle(Brand.secondary)
                        ForEach(loggedLifts) { lift in
                            let workCount = current.workingSets.filter { $0.exercise == lift.exercise }.count
                            let countLabel: String = {
                                if workCount > 0 {
                                    return "\(workCount) \(workCount == 1 ? "work set" : "work sets") logged"
                                }
                                let total = current.completed.filter { $0.exercise == lift.exercise }.count
                                return "\(total) warm-up \(total == 1 ? "set" : "sets") logged"
                            }()
                            Rule()
                            let layout = type.isAccessibilitySize
                                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                                : AnyLayout(HStackLayout(spacing: 8))
                            layout {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(lift.exercise.title).font(.subheadline.weight(.semibold))
                                    Text(countLabel).font(.footnote).foregroundStyle(Brand.secondary)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                RatingControls(
                                    exercise: lift.exercise,
                                    current: store.log.preferences[lift.exercise] ?? .neutral
                                ) { preference in
                                    store.setPreference(preference, for: lift.exercise, keepOrder: true)
                                }
                            }
                        }
                    }
                    .panel()
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                Button {
                    store.dismissCompletedSummary()
                } label: {
                    Text("Done · \(store.nextDay.shortTitle) is next")
                        .font(.headline)
                        .frame(maxWidth: .infinity, minHeight: 52)
                }
                .buttonStyle(MainActionStyle())
                .padding(.horizontal, 18).padding(.vertical, 6)
                .frame(maxWidth: 640)
                .background(Brand.canvas)
                .accessibilityIdentifier("dismissWorkoutSummary")
            }
            .toolbar(.hidden, for: .navigationBar)
            .sheet(isPresented: $ratingWorkout) {
                WorkoutReviewEditor(target: .session(current.id), review: nil, defaultMuscles: reviewMuscles,
                                    prefill: WorkoutReview.prefill(for: current))
            }
            .sheet(isPresented: $exporting) {
                VStack(alignment: .leading, spacing: 18) {
                    SectionHeading("Share workout")
                    WorkoutExportActions(session: current)
                    Button("Done") { exporting = false }.frame(minHeight: 44)
                }
                .padding(18)
                .presentationDetents(type.isAccessibilitySize ? [.large] : [.medium])
                .presentationDragIndicator(.visible)
            }
            .sheet(isPresented: $savingRoutine) {
                SaveRoutineSheet(initialName: "\(current.plan.split.shortTitle) routine",
                                 lifts: performedExercises, initialPinned: []) { name, pinned, mode in
                    store.saveSessionAsRoutine(current, name: name, pinned: pinned, defaultMode: mode)
                }
            }
        }
    }
}

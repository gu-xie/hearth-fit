import SwiftUI

struct WorkoutSummarySheet: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    let session: TrainingSession

    private var liveSession: TrainingSession {
        store.log.history.first { $0.id == session.id } ?? session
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
        "\(liveSession.startedAt.formatted(date: .abbreviated, time: .shortened)) · \(duration(liveSession.elapsed))"
    }

    var body: some View {
        let current = liveSession
        NavigationStack {
            TrainingPage(spacing: 14) { _ in
                VStack(alignment: .leading, spacing: 10) {
                    Label("Workout saved", systemImage: "checkmark.circle.fill")
                        .font(.title2.bold())
                        .foregroundStyle(Brand.success)
                        .accessibilityAddTraits(.isHeader)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(current.plan.split.rawValue)
                            .font(.headline)
                            .foregroundStyle(Brand.text)
                        Text(headerSubtitle)
                            .font(.footnote.monospacedDigit())
                            .foregroundStyle(Brand.secondary)
                    }
                    SessionTrace(session: current)
                        .frame(maxWidth: 290)
                }

                if !current.workingSets.isEmpty {
                    SessionRecapCard(recap: store.recap(for: current))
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

                if !current.completed.isEmpty {
                    WorkoutExportActions(session: current)
                }

                let linked = store.healthMatches.linked[current.id]
                if let linked, let review = linked.review, current.review == nil {
                    WorkoutReviewView(
                        target: .imported(linked.id),
                        review: review,
                        defaultMuscles: reviewMuscles
                    )
                } else {
                    WorkoutReviewView(
                        target: .session(current.id),
                        review: current.review,
                        defaultMuscles: reviewMuscles,
                        prefill: current.review == nil ? WorkoutReview.prefill(for: current) : nil
                    )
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
                ActionBar {
                    Text(current.plan.gym.name)
                        .font(.footnote)
                        .foregroundStyle(Brand.secondary)
                } action: {
                    Button("Done") {
                        store.dismissCompletedSummary()
                    }
                    .accessibilityIdentifier("doneWorkoutSummary")
                }
            }
            .navigationTitle("Workout summary")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        store.dismissCompletedSummary()
                    }
                    .accessibilityIdentifier("dismissWorkoutSummary")
                }
            }
        }
    }
}

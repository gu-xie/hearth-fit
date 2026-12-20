import SwiftUI

struct JournalView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.calendar) private var calendar
    @State private var inspecting: TrainingSession?
    @State private var searching = false
    @State private var query = ""
    @FocusState private var focused: Bool
    let onReplay: () -> Void

    private var entries: [TrainingSession] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty else { return store.log.history }
        return store.log.history.filter { session in
            session.plan.split.rawValue.localizedCaseInsensitiveContains(term) ||
            session.plan.gym.name.localizedCaseInsensitiveContains(term) ||
            session.completed.contains { $0.exercise.title.localizedCaseInsensitiveContains(term) }
        }
    }

    var body: some View {
        let history = entries
        TrainingPage {
            HStack {
                PageTitle("Journal")
                if !store.log.history.isEmpty {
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
                TextField("Exercise, gym or split", text: $query)
                    .focused($focused).font(.subheadline)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .submitLabel(.search).textFieldStyle(.roundedBorder)
                    .accessibilityIdentifier("journalSearch")
            }
            if store.log.history.isEmpty {
                SteelBar(draftingLines: true).frame(height: 86)
                SectionHeading("Your first page")
                Text("Finish a workout to see every set here. You can bring the lifts back to Today, even at a different gym.")
                    .font(.subheadline).foregroundStyle(Brand.secondary)
            } else if history.isEmpty {
                Text("No matching workouts. Try a lift, a gym or a split.")
                    .font(.subheadline).foregroundStyle(Brand.secondary)
            } else {
                let summary = type > .xxLarge
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 5))
                    : AnyLayout(HStackLayout(alignment: .top, spacing: 10))
                summary {
                    metric(String(history.count), history.count == 1 ? "Workout" : "Workouts")
                    metric(String(history.reduce(0) { $0 + $1.workingSets.count }), "Work sets")
                    metric(duration(history.reduce(0) { $0 + $1.elapsed }), "Time")
                }
                LazyVStack(spacing: 0) {
                    ForEach(Array(history.enumerated()), id: \.element.id) { index, session in
                        if index == 0 || !calendar.isDate(history[index - 1].startedAt, equalTo: session.startedAt, toGranularity: .month) {
                            IndexLabel(session.startedAt.formatted(.dateTime.month(.wide).year()))
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.top, 13).padding(.bottom, 8)
                            Rule()
                        }
                        Button { inspecting = session } label: {
                            JournalEntry(session: session)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("history.\(index)")
                        Rule()
                    }
                }
            }
        }
        .scrollDismissesKeyboard(.interactively)
        .sheet(item: $inspecting) { session in
            SessionDetail(session: session, onReplay: onReplay)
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
    @State private var preview: MovementRoutine?
    let session: TrainingSession
    let onReplay: () -> Void

    var body: some View {
        NavigationStack {
            TrainingPage {
                Text(session.startedAt.formatted(date: .abbreviated, time: .shortened))
                    .font(.footnote).foregroundStyle(Brand.secondary)
                Text("\(session.plan.gym.name) · \(duration(session.elapsed)) · \(session.workingSets.count) work sets")
                    .font(.subheadline.weight(.medium))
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
                                   tint: Brand.color(for: lift.exercise.muscle.group))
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
            .navigationTitle(session.plan.split.rawValue)
            .fullScreenCover(item: $preview) { RoutinePreview(routine: $0) }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}

private extension TrainingSession {
    var elapsed: TimeInterval { max(0, (finishedAt ?? startedAt).timeIntervalSince(startedAt)) }
}

private func duration(_ seconds: TimeInterval) -> String {
    seconds < 60 ? "<1 min" : "\(Int(seconds / 60)) min"
}

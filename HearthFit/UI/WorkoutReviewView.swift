import SwiftUI

extension TrainingRotation {
    var reason: String {
        "You marked \(completed.shortTitle) in Journal. Your plan suggests \(next.shortTitle) next."
    }
}

/// Capture the original destination when opening the editor. A refresh can
/// remove a matched Health workout while a local session is still on screen.
enum JournalSelection: Hashable, Identifiable {
    case session(UUID)
    case imported(UUID)

    var id: Self { self }
    var isImported: Bool {
        if case .imported = self { return true }
        return false
    }
}

struct WorkoutReviewView: View {
    @Environment(WorkoutStore.self) private var store
    let target: JournalSelection
    let review: WorkoutReview?
    let defaultMuscles: [Muscle]
    var prefill: WorkoutReview? = nil
    var autoRating: WorkoutAutoRating? = nil
    var isCardio: Bool = false
    var onOpenEditor: ((JournalSelection, WorkoutReview?, [Muscle], WorkoutReview?) -> Void)? = nil
    @State private var editing: JournalSelection?

    private var rowTitle: String {
        if review != nil {
            return autoRating != nil ? "Edited · Edit" : "Edit workout review"
        }
        return autoRating != nil ? "Auto-rated · Edit" : "Auto-rated · Edit"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            Button {
                if let onOpenEditor {
                    onOpenEditor(target, review, defaultMuscles, prefill)
                } else {
                    editing = target
                }
            } label: {
                HStack(spacing: 10) {
                    Image(systemName: "square.and.pencil").font(.title3)
                    Text(rowTitle)
                        .font(.body.weight(.semibold))
                    Spacer(minLength: 0)
                    Image(systemName: "chevron.right").font(.caption.bold())
                }
                .multilineTextAlignment(.leading)
                .foregroundStyle(Brand.accent)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("review.open")
            if let review {
                ReviewSummary(review: review)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("review.summary")
                if let rotation = store.rotation(for: store.log.method), matches(rotation.source) {
                    Label("Up next in your plan · \(rotation.next.rawValue)", systemImage: "arrow.right.circle")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(Brand.accent)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("review.nextDay")
                }
            } else if let autoRating {
                Text(autoRating.summaryLine)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text)
                    .monospacedDigit()
                    .accessibilityIdentifier("review.autoSummary")
                if !isCardio {
                    Text("Tap Edit to adjust focus, effort, or soreness.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
            } else if !isCardio {
                Text("Tap Edit to adjust focus, effort, or soreness.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
            }
        }
        .panel()
        .sheet(item: $editing) { selected in
            WorkoutReviewEditor(
                target: selected,
                review: review,
                defaultMuscles: defaultMuscles,
                prefill: prefill,
                isCardio: isCardio
            )
        }
        .onChange(of: target) { editing = nil }
    }

    private func matches(_ source: TrainingRotation.Source) -> Bool {
        switch (target, source) {
        case (.session(let id), .local(let linked)), (.imported(let id), .imported(let linked)): id == linked
        default: false
        }
    }
}

struct ReviewSummary: View {
    let review: WorkoutReview
    var compact = false

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            let title = [review.focusTitle, review.effort.map { "Effort \($0)/10" }]
                .compactMap { $0 }.joined(separator: " · ")
            if !title.isEmpty {
                Text(title).font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.text).monospacedDigit()
            }
            feeling(.sore, color: Brand.caution)
            feeling(.fine, color: Brand.success)
            if !review.notes.isEmpty {
                if compact {
                    Label("Notes added", systemImage: "note.text")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                } else {
                    Text(review.notes).font(.subheadline).padding(.top, 2)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    @ViewBuilder
    private func feeling(_ value: WorkoutReview.Feeling, color: Color) -> some View {
        let names = Muscle.allCases.filter { review.feelings[$0] == value }.map(\.rawValue)
        if !names.isEmpty {
            Text(value.rawValue + " · " + names.joined(separator: ", "))
                .font(.footnote.weight(.medium)).foregroundStyle(color)
        }
    }
}

struct SetupStrengthReview: View {
    let workout: HealthWorkout
    let method: TrainingMethod
    @State private var editing = false

    var body: some View {
        Button { editing = true } label: {
            HStack(spacing: 10) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Latest strength workout").font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                    Text("\(workout.startedAt.formatted(date: .abbreviated, time: .shortened)) · \(workout.source)")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                    Text(workout.review?.focusTitle.map { "\($0) · Edit review" } ?? "What did you train?")
                        .font(.subheadline.weight(.semibold))
                }
                Spacer(minLength: 0)
                Image(systemName: "square.and.pencil").accessibilityHidden(true)
            }
            .multilineTextAlignment(.leading)
            .frame(minHeight: 44)
            .padding(.vertical, 5)
            .contentShape(Rectangle())
        }
        .accessibilityIdentifier("setup.classifyStrength")
        .sheet(isPresented: $editing) {
            WorkoutReviewEditor(target: .imported(workout.id), review: workout.review,
                                defaultMuscles: [], setupMethod: method)
        }
    }
}

struct WorkoutReviewEditor: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    let target: JournalSelection
    let defaultMuscles: [Muscle]
    let original: WorkoutReview?
    let initialDraft: WorkoutReview
    let prefilled: Bool
    let setupMethod: TrainingMethod?
    let isCardio: Bool
    @State private var draft: WorkoutReview
    @State private var custom: Bool
    @State private var showAll = false
    @State private var showCardioSoreness: Bool
    @State private var saveIssue: String?

    init(
        target: JournalSelection,
        review: WorkoutReview?,
        defaultMuscles: [Muscle],
        setupMethod: TrainingMethod? = nil,
        prefill: WorkoutReview? = nil,
        isCardio: Bool = false
    ) {
        self.target = target
        self.setupMethod = setupMethod
        self.defaultMuscles = defaultMuscles
        self.isCardio = isCardio
        original = review
        let startDraft = review ?? prefill ?? WorkoutReview()
        initialDraft = startDraft
        prefilled = (review == nil && prefill != nil && !(prefill?.isEmpty ?? true))
        _draft = State(initialValue: startDraft)
        _custom = State(initialValue: !startDraft.customMuscles.isEmpty)
        _showCardioSoreness = State(initialValue: !isCardio || !startDraft.feelings.isEmpty)
    }

    private var hasUnsavedEdits: Bool { draft != initialDraft }
    private var invalid: Bool { !draft.isValid || (draft.isEmpty && original == nil) }

    var body: some View {
        NavigationStack {
            TrainingPage {
                if original != nil && draft.isEmpty {
                    Text("Save to remove this review. Your workout stays in Journal.")
                        .font(.footnote.weight(.medium)).foregroundStyle(Brand.caution)
                }
                focus
                Rule()
                effort
                Rule()
                feelings
                Rule()
                notes
                if target.isImported {
                    Text("This review stays on this device. It’s excluded from exports and never changes Apple Health.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                } else {
                    Text("This review is part of your training log. It keeps your recorded sets and training schedule intact.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
                if original != nil {
                    Button(role: .destructive) {
                        draft = WorkoutReview()
                        custom = false
                        showAll = false
                    } label: {
                        Text("Clear review").frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("review.clear")
                    .disabled(draft.isEmpty)
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("Review workout")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(hasUnsavedEdits)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: {
                        Image(systemName: "xmark").fontWeight(.semibold).foregroundStyle(Brand.text)
                    }
                    .accessibilityLabel("Cancel")
                    .accessibilityIdentifier("review.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(action: save) {
                        Image(systemName: "checkmark").fontWeight(.bold)
                    }
                    .accessibilityLabel("Save")
                    .disabled(invalid)
                    .accessibilityIdentifier("review.save")
                }
            }
            .alert("Couldn’t save this review", isPresented: Binding(
                get: { saveIssue != nil }, set: { if !$0 { saveIssue = nil } }
            )) {
                Button("OK") {}
            } message: {
                Text(saveIssue ?? "")
            }
        }
    }

    private func save() {
        guard !invalid else { return }
        var cleaned = draft
        cleaned.notes = cleaned.notes.trimmingCharacters(in: .whitespacesAndNewlines)
        let review = cleaned.isEmpty ? nil : cleaned
        let saved: Bool
        switch target {
        case .session(let id): saved = store.reviewSession(id, review: review)
        case .imported(let id): saved = store.health.reviewWorkout(id, review: review, in: store)
        }
        if saved {
            dismiss()
        } else {
            saveIssue = store.message ?? (target.isImported ? store.health.reviewIssue : nil)
                ?? "Your edits are still here. Try saving again."
            store.message = nil
        }
    }

    private var focusColumns: [GridItem] {
        let count = type.isAccessibilitySize ? 1 : (type > .xLarge ? 2 : 3)
        return Array(repeating: GridItem(.flexible(), spacing: 6), count: count)
    }

    private var focus: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeading("What did you train?")
            if prefilled {
                Text("Pre-filled from your tracked workout. Adjust anything as needed.")
                    .font(.footnote).foregroundStyle(Brand.accent)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("review.prefilledNote")
            }
            if target.isImported && store.log.health?.useForRecovery == true && (setupMethod ?? store.log.method) != .fullBody {
                Text("Your latest training day guides the next workout on Today. You can always pick another day.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            LazyVGrid(columns: focusColumns, spacing: 6) {
                ForEach([Split.push, .pull, .legs, .upper, .lower, .full], id: \.self) { split in
                    choice(split.rawValue, selected: draft.split == split) {
                        draft.split = draft.split == split ? nil : split
                        draft.customMuscles = []
                        custom = false
                    }
                    .accessibilityIdentifier("review.focus.\(split.rawValue)")
                }
            }
            Button {
                if custom {
                    draft.customMuscles = []
                } else {
                    draft.customMuscles = Set(draft.muscles)
                    draft.split = nil
                }
                custom.toggle()
            } label: {
                HStack {
                    Image(systemName: custom ? "checkmark.circle.fill" : "circle")
                    Text("Choose specific muscles").font(.subheadline.weight(.semibold))
                    Spacer()
                    Image(systemName: custom ? "chevron.up" : "chevron.down").font(.caption.bold())
                }
                .frame(minHeight: 44).contentShape(Rectangle())
            }
            .accessibilityAddTraits(custom ? .isSelected : [])
            .accessibilityIdentifier("review.focus.custom")
            if custom {
                Text("Select any muscles you trained. Tap again to remove one.")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                LazyVGrid(columns: focusColumns, spacing: 6) {
                    ForEach(Muscle.allCases, id: \.self) { muscle in
                        let selected = draft.customMuscles.contains(muscle)
                        choice(muscle.rawValue, selected: selected) {
                            if selected { draft.customMuscles.remove(muscle) }
                            else { draft.customMuscles.insert(muscle) }
                        }
                        .accessibilityIdentifier("review.muscle.\(muscle.rawValue)")
                    }
                }
            }
        }
    }

    private var effort: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeading("Overall effort")
            Text("1 is easy. 10 is all out. Tap again to clear.")
                .font(.footnote).foregroundStyle(Brand.secondary)
            let columns = type.isAccessibilitySize ? 3 : 5
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: columns), spacing: 6) {
                ForEach(1...10, id: \.self) { score in
                    choice(String(score), selected: draft.effort == score) {
                        draft.effort = draft.effort == score ? nil : score
                    }
                    .accessibilityLabel("\(score) out of 10")
                    .accessibilityIdentifier("review.effort.\(score)")
                }
            }
            .sensoryFeedback(.selection, trigger: draft.effort)
        }
    }

    private var feelings: some View {
        let trained = draft.muscles.isEmpty ? defaultMuscles : draft.muscles
        let visible = trained.isEmpty || showAll ? Muscle.allCases : Muscle.allCases.filter {
            trained.contains($0) || draft.feelings[$0] != nil
                || ($0 == .core && !target.isImported && defaultMuscles.contains(.core))
        }
        return VStack(alignment: .leading, spacing: 8) {
            if isCardio && !showCardioSoreness {
                Button {
                    showCardioSoreness = true
                } label: {
                    HStack {
                        Text("Muscle soreness (optional)")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.accent)
                        Spacer()
                        Image(systemName: "chevron.down")
                            .font(.caption.bold())
                            .foregroundStyle(Brand.accent)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("review.cardioSorenessToggle")
            } else {
                SectionHeading("How do your muscles feel?")
                if target.isImported && store.log.health?.useForRecovery != true {
                    Text("Use for recovery is off. Your answers stay in Journal.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                } else {
                    Text("Auto uses the estimate. Fine removes this workout’s fatigue for that muscle. Sore flags it for recovery.")
                        .font(.footnote).foregroundStyle(Brand.secondary)
                }
                ForEach(visible, id: \.self) { muscle in
                    feelingRow(muscle)
                }
                if visible.count < Muscle.allCases.count {
                    Button { showAll = true } label: {
                        Text("Show all muscles").frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("review.showAll")
                }
            }
        }
    }

    private func feelingRow(_ muscle: Muscle) -> some View {
        let layout = type > .large
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(spacing: 6))
        return layout {
            Text(muscle.rawValue)
                .font(.subheadline.weight(.medium))
                .frame(maxWidth: .infinity, alignment: .leading)
            let choices = type > .accessibility2
                ? AnyLayout(VStackLayout(spacing: 4))
                : AnyLayout(HStackLayout(spacing: 4))
            choices {
                feelingChoice(muscle, nil)
                feelingChoice(muscle, .fine)
                feelingChoice(muscle, .sore)
            }
            .frame(maxWidth: type > .large ? .infinity : 180)
        }
    }

    private func feelingChoice(_ muscle: Muscle, _ value: WorkoutReview.Feeling?) -> some View {
        let selected = draft.feelings[muscle] == value
        let label = value?.rawValue ?? "Auto"
        return choice(label, selected: selected, neutral: value == nil) {
            draft.feelings[muscle] = selected ? nil : value
        }
        .accessibilityLabel("\(muscle.rawValue), \(label)")
        .accessibilityIdentifier("review.feeling.\(muscle.rawValue).\(label.lowercased())")
    }

    private func choice(
        _ title: String, selected: Bool, neutral: Bool = false, action: @escaping () -> Void
    ) -> some View {
        let fill = neutral ? Brand.raised : Brand.accent
        let border = neutral ? Brand.control : Brand.accent
        return Button(action: action) {
            Text(title).font(.subheadline.weight(.semibold)).monospacedDigit()
                .foregroundStyle(selected && !neutral ? Brand.onAccent : Brand.text)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 3)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(selected ? fill : Brand.surface, in: Plate(cut: 6))
                .overlay(Plate(cut: 6).stroke(selected ? border : Brand.separator, lineWidth: selected ? 2 : 1))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var notes: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionHeading("What did you do?")
            TextField("Exercises, sets or other notes", text: $draft.notes, axis: .vertical)
                .lineLimit(2...7)
                .accessibilityLabel("Workout notes")
                .accessibilityIdentifier("review.notes")
                .panel()
            Text("\(draft.notes.count) of \(WorkoutReview.noteLimit) characters")
                .font(.caption.monospacedDigit())
                .foregroundStyle(draft.notes.count > WorkoutReview.noteLimit ? Brand.danger : Brand.secondary)
        }
    }
}

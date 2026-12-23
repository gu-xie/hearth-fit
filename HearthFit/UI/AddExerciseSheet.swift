import SwiftUI

struct AddExerciseSheet: View {
    private enum Filter: String, CaseIterable, Identifiable {
        case all = "All"
        case push = "Push"
        case pull = "Pull"
        case legs = "Legs"
        case core = "Core"

        var id: Self { self }

        func matches(_ lift: Exercise) -> Bool {
            switch self {
            case .all: true
            case .push: !lift.isCore && lift.muscle.group == .push
            case .pull: !lift.isCore && lift.muscle.group == .pull
            case .legs: !lift.isCore && lift.muscle.group == .legs
            case .core: lift.isCore
            }
        }
    }

    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss

    let exercises: [Exercise]
    let selected: Set<Exercise>
    let gym: Gym
    let light: Bool
    var canRemoveLast = true
    let onAdd: (Exercise) -> Void
    var onRemove: ((Exercise) -> Void)? = nil

    @State private var search = ""
    @State private var filter: Filter = .all
    @State private var preview: MovementRoutine?

    private var filtered: [Exercise] {
        exercises.filter { lift in
            filter.matches(lift) && lift.matchesLibrarySearch(search)
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                filterBar
                Rule()
                List {
                    if filtered.isEmpty {
                        Text("No eligible exercises match this search or filter.")
                            .font(.subheadline)
                            .foregroundStyle(Brand.secondary)
                            .listRowBackground(Brand.canvas)
                    } else {
                        ForEach(filtered) { lift in
                            row(lift)
                                .listRowBackground(Brand.surface)
                        }
                    }
                }
                .formSurface()
            }
            .background(Brand.canvas.ignoresSafeArea())
            .searchable(
                text: $search,
                placement: .navigationBarDrawer(displayMode: .always),
                prompt: "Exercise, muscle or equipment"
            )
            .navigationTitle("Add exercises")
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(Brand.canvas, for: .navigationBar)
            .toolbarBackground(.visible, for: .navigationBar)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .accessibilityIdentifier("doneAddExercises")
                }
            }
            .fullScreenCover(item: $preview) { routine in
                RoutinePreview(routine: routine)
            }
        }
    }

    private var filterBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(Filter.allCases) { option in
                    let isActive = filter == option
                    Button {
                        filter = option
                    } label: {
                        Text(option.rawValue)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(isActive ? Brand.onAccent : Brand.text)
                            .padding(.horizontal, 14)
                            .frame(minHeight: 44)
                            .background(isActive ? Brand.accent : Brand.surface, in: Plate(cut: 6))
                            .overlay {
                                Plate(cut: 6)
                                    .stroke(isActive ? Brand.accent : Brand.separator, lineWidth: 0.8)
                            }
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isActive ? .isSelected : [])
                    .accessibilityIdentifier("addExerciseFilter.\(option.rawValue)")
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 8)
        }
        .background(Brand.canvas)
    }

    private func row(_ lift: Exercise) -> some View {
        let isAdded = selected.contains(lift)
        let disableRemove = isAdded && (!canRemoveLast && selected.count <= 1)
        let tint = Brand.color(for: lift.muscle.group)
        let suggestedLoad: Double? = {
            guard gym.range(for: lift) != nil else { return nil }
            return store.log.suggestion(for: lift, in: gym, light: light)?.load
        }()

        return HStack(spacing: 12) {
            WatchExerciseButton(exercise: lift) {
                preview = MovementRoutine(exercise: lift)
            }

            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(lift.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.text)
                    if lift.isCore {
                        Text("Core")
                            .font(.caption2.weight(.semibold))
                            .foregroundStyle(tint)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 2)
                            .background(tint.opacity(0.14), in: Plate(cut: 3))
                    }
                }
                Text(lift.isCore
                    ? "\(lift.equipmentLabel) · \(lift.tier.rawValue)"
                    : "\(lift.muscle.rawValue) · \(lift.equipmentLabel) · \(lift.tier.rawValue)")
                    .font(.caption)
                    .foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                if let suggestedLoad, suggestedLoad > 0 {
                    Text("Suggested ~\(suggestedLoad.loadLabel) \(gym.unit.rawValue)")
                        .font(.caption2.weight(.medium).monospacedDigit())
                        .foregroundStyle(Brand.accent)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            Button {
                if isAdded {
                    onRemove?(lift)
                } else {
                    onAdd(lift)
                }
            } label: {
                Image(systemName: isAdded ? "checkmark.circle.fill" : "plus.circle")
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(isAdded ? Brand.success : Brand.accent)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .disabled(disableRemove || (isAdded && onRemove == nil))
            .accessibilityLabel(isAdded ? "Remove \(lift.title)" : "Add \(lift.title)")
            .accessibilityValue(isAdded ? "Added" : "Not added")
            .accessibilityIdentifier("pickDraftLift.\(lift.rawValue)")
        }
        .padding(.vertical, 4)
    }
}

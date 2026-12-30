import SwiftUI

extension View {
    /// Day, split and schedule changes can all replace the same Today draft.
    func confirmDraftReplacement<Value>(
        _ pending: Binding<Value?>, title: @escaping (Value) -> String,
        apply: @escaping (Value) -> Void
    ) -> some View {
        alert("Change today’s workout?", isPresented: Binding(
            get: { pending.wrappedValue != nil },
            set: { if !$0 { pending.wrappedValue = nil } }
        ), presenting: pending.wrappedValue) { change in
            Button(title(change), role: .destructive) { apply(change) }
            Button("Keep current workout", role: .cancel) {}
        } message: { _ in
            Text("This replaces today’s edits. Your saved routines and history stay unchanged.")
        }
    }
}

/// The three colors always read push, pull, legs. Spacing groups them by day.
struct SplitMark: View {
    let method: TrainingMethod
    var scale: CGFloat = 1
    var spread: CGFloat = 1

    var body: some View {
        HStack(spacing: 0) {
            ForEach(TrainingGroup.splitGroups, id: \.self) { group in
                let separate = method == .pushPullLegs || (method == .upperLower && group == .legs)
                Plate(cut: 2.5 * scale)
                    .fill(Brand.color(for: group))
                    .frame(width: 5 * scale, height: 18 * scale)
                    .padding(.leading, group == .push ? 0 : (1.5 + (separate ? 4 * spread : 0)) * scale)
            }
        }
        .frame(width: 28 * scale)
        .accessibilityHidden(true)
    }
}

struct MethodButton: View {
    @Environment(WorkoutStore.self) private var store
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 9) {
                SplitMark(method: store.log.method)
                Text(store.log.method.rawValue).font(.headline).tracking(-0.35)
                Image(systemName: "chevron.down").font(.caption2.bold()).foregroundStyle(Brand.secondary)
            }
            .multilineTextAlignment(.leading)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Training split")
        .accessibilityValue(store.log.method.rawValue)
        .accessibilityHint("Switch between full body, push pull legs, or upper lower")
        .accessibilityIdentifier("trainingMethod")
    }
}

struct MethodPickerView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var appeared = false
    @State private var pendingMethod: TrainingMethod?

    var body: some View {
        NavigationStack {
            TrainingPage {
                Text("Choose how you train across sessions. You can switch anytime without losing your place.")
                    .font(.subheadline).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                VStack(spacing: 0) {
                    Rule()
                    ForEach(TrainingMethod.allCases) { method in
                        let selected = store.log.method == method
                        Button {
                            if selected { dismiss() }
                            else if store.hasCustomizedDraft { pendingMethod = method }
                            else { choose(method) }
                        } label: {
                            HStack(spacing: 15) {
                                if !type.isAccessibilitySize {
                                    SplitMark(method: method, scale: 1.6, spread: appeared || reduceMotion ? 1 : 0)
                                        .animation(reduceMotion ? nil : .spring(duration: 0.46, bounce: 0.22).delay(0.10),
                                                   value: appeared)
                                }
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(method.rawValue).font(.headline)
                                    Text(description(method)).font(.footnote)
                                        .foregroundStyle(Brand.secondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                                Spacer(minLength: 0)
                                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                                    .font(.title3).foregroundStyle(selected ? Brand.accent : Brand.control)
                            }
                            .multilineTextAlignment(.leading)
                            .padding(.vertical, 17)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("method.\(method)")
                        .accessibilityAddTraits(selected ? .isSelected : [])
                        Rule()
                    }
                }
                Label(store.log.health?.importWorkouts == true && store.log.health?.useForRecovery == true
                      ? "Log a work set or label a workout in Journal to guide the next day."
                      : "Save at least one work set to advance to the next day.", systemImage: "arrow.triangle.2.circlepath")
                    .font(.footnote).foregroundStyle(Brand.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .navigationTitle("Training split")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .confirmDraftReplacement($pendingMethod, title: { "Switch to \($0.rawValue)" }, apply: choose)
        .onAppear { appeared = true }
        .presentationDetents(type > .large ? [.large] : [.height(466), .large])
        .presentationDragIndicator(.visible)
    }

    private func choose(_ method: TrainingMethod) {
        if store.chooseMethod(method) { dismiss() }
    }

    private func description(_ method: TrainingMethod) -> String {
        let next = store.nextDay(for: method)
        switch method {
        case .fullBody: return "Train your whole body each session."
        case .pushPullLegs:
            return "Rotate through three days. \(next.shortTitle) is next."
        case .upperLower:
            return "Alternate two days. \(next.shortTitle) is next."
        }
    }
}

/// Only show days that belong to the selected routine. The moving plate
/// follows today's choice. It doesn't move the saved rotation by itself.
struct DayTrack: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var type
    @Namespace private var track
    let onSelect: (Split) -> Void

    var body: some View {
        let days = store.log.method.days
        let layout = type.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: 3))
            : AnyLayout(HStackLayout(spacing: 4))
        layout {
            ForEach(days, id: \.self) { day in
                let current = store.split == day && !store.isReplay
                let tint = Brand.color(for: day.groups[0])
                Button {
                    if !current { onSelect(day) }
                } label: {
                    HStack(spacing: 7) {
                        if type <= .xLarge {
                            Plate(cut: 2).fill(current ? Brand.onAccent : tint)
                                .frame(width: 5, height: 17)
                        }
                        Text(day.shortTitle)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(current ? Brand.onAccent : Brand.secondary)
                    }
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background {
                        if current {
                            Plate(cut: 7).fill(tint)
                                .matchedGeometryEffect(id: "selectedDay", in: track)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("split.\(day.rawValue)")
                .accessibilityLabel(day.rawValue)
                .accessibilityAddTraits(current ? .isSelected : [])
                .accessibilityHint("Train \(day.shortTitle) today. \(store.log.method.after(day).shortTitle) follows when you save.")
            }
        }
        .padding(3)
        .background(Brand.surface, in: Plate(cut: 9))
        .animation(reduceMotion ? nil : .spring(duration: 0.35, bounce: 0.13), value: store.split)
        .sensoryFeedback(.selection, trigger: store.split)
    }
}

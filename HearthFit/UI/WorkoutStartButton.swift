import SwiftUI

// Resolve the actual scroll pane in the tab's coordinate space. This follows
// folding, the centered width cap and accessibility reflow without a screen-size guess.
private struct WorkoutStartPlacement: PreferenceKey {
    struct Value {
        var pane: Anchor<CGRect>?
        var blocked = false
    }

    static var defaultValue: Value { Value() }

    static func reduce(value: inout Value, nextValue: () -> Value) {
        let next = nextValue()
        value.pane = next.pane ?? value.pane
        value.blocked = value.blocked || next.blocked
    }
}

enum WorkoutStartLayout {
    static let diameter: CGFloat = 56
    static let margin: CGFloat = 16
    static let clearance = diameter + 2 * margin
}

extension View {
    func workoutStartPane(enabled: Bool = true) -> some View {
        contentMargins(.bottom, enabled ? WorkoutStartLayout.clearance : nil, for: .scrollContent)
            .anchorPreference(key: WorkoutStartPlacement.self, value: .bounds) {
                .init(pane: enabled ? $0 : nil)
            }
    }

    func blocksWorkoutStart(_ blocked: Bool) -> some View {
        transformPreference(WorkoutStartPlacement.self) { $0.blocked = $0.blocked || blocked }
    }

    func workoutStartButton(visible: Bool, action: @escaping () -> Void) -> some View {
        overlayPreferenceValue(WorkoutStartPlacement.self) { placement in
            if visible, !placement.blocked, let pane = placement.pane {
                GeometryReader { geometry in
                    // Health's nested navigation stack has its own bottom inset.
                    // Use the tab container's baseline for every destination.
                    let bounds = geometry[pane]
                    let inset = WorkoutStartLayout.margin + WorkoutStartLayout.diameter / 2
                    Button(action: action) {
                        Image(systemName: "plus")
                            .font(.system(size: 24, weight: .semibold))
                            .foregroundStyle(Brand.onAccent)
                            .frame(width: WorkoutStartLayout.diameter, height: WorkoutStartLayout.diameter)
                            .background(Brand.accent, in: Circle())
                            .contentShape(Circle())
                            .shadow(color: .black.opacity(0.2), radius: 5, y: 2)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Start workout")
                    .accessibilityIdentifier("workoutStart")
                    .position(x: bounds.maxX - inset, y: geometry.size.height - inset)
                    .transition(.identity)
                }
            }
        }
    }
}

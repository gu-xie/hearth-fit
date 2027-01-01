import SwiftUI

private struct WorkoutStartPlacement: PreferenceKey {
    struct Value {
        var enabled = false
        var blocked = false
    }

    static var defaultValue: Value { Value() }

    static func reduce(value: inout Value, nextValue: () -> Value) {
        let next = nextValue()
        value.enabled = value.enabled || next.enabled
        value.blocked = value.blocked || next.blocked
    }
}

enum WorkoutStartLayout {
    static let diameter: CGFloat = 56
    static let margin: CGFloat = 16
    static let clearance = diameter + 2 * margin

    // The 720 pt design has two 354 pt panes separated by a 12 pt hinge.
    static func paneWidth(_ width: CGFloat) -> CGFloat {
        width >= HealthV5Layout.duoBreakpoint ? (width - 12) / 2 : width
    }
}

extension View {
    func workoutStartPane() -> some View {
        contentMargins(.bottom, WorkoutStartLayout.clearance, for: .scrollContent)
            .transformPreference(WorkoutStartPlacement.self) { $0.enabled = true }
    }

    func blocksWorkoutStart(_ blocked: Bool) -> some View {
        transformPreference(WorkoutStartPlacement.self) { $0.blocked = $0.blocked || blocked }
    }

    func workoutStartButton(visible: Bool, action: @escaping () -> Void) -> some View {
        overlayPreferenceValue(WorkoutStartPlacement.self, alignment: .bottomTrailing) { placement in
            WorkoutStartButton(visible: visible && placement.enabled && !placement.blocked, action: action)
        }
    }
}

private struct WorkoutStartButton: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let visible: Bool
    let action: () -> Void

    var body: some View {
        ZStack {
            if visible {
                Button(action: action) {
                    // Lucide-style play outline with round joins on a 24-unit grid.
                    Path { path in
                        path.move(to: CGPoint(x: 6, y: 4))
                        path.addLine(to: CGPoint(x: 20, y: 12))
                        path.addLine(to: CGPoint(x: 6, y: 20))
                        path.closeSubpath()
                    }
                    .stroke(style: StrokeStyle(lineWidth: 2.3, lineJoin: .round))
                    .frame(width: 24, height: 24)
                    .foregroundStyle(Brand.onAccent)
                    .frame(width: WorkoutStartLayout.diameter, height: WorkoutStartLayout.diameter)
                    .background(Brand.accent, in: Circle())
                    .contentShape(Circle())
                    .shadow(color: .black.opacity(0.25), radius: 6, y: 3)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Start workout")
                .accessibilityIdentifier("workoutStart")
                .transition(.scale(scale: 0.9).combined(with: .opacity))
            }
        }
        .frame(width: WorkoutStartLayout.diameter, height: WorkoutStartLayout.diameter)
        .padding(WorkoutStartLayout.margin)
        .animation(reduceMotion ? nil : .easeInOut(duration: 0.15), value: visible)
    }
}

/// Present inside the safe content width. A system sheet would span both Duo panes.
struct WorkoutStartPresentation: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(WorkoutStore.self) private var store
    @Binding var isPresented: Bool
    let gym: Gym
    let startEmpty: () -> Void

    func body(content: Content) -> some View {
        content
            .accessibilityHidden(isPresented)
            .allowsHitTesting(!isPresented)
            .overlay {
                GeometryReader { geometry in
                    ZStack(alignment: .bottomTrailing) {
                        if isPresented {
                            Color.black.opacity(0.48)
                                .ignoresSafeArea()
                                .onTapGesture { isPresented = false }
                                .accessibilityHidden(true)
                                .transition(.opacity)
                            WorkoutStartSheet(gym: gym, close: { isPresented = false }, startEmpty: startEmpty)
                                .frame(width: WorkoutStartLayout.paneWidth(geometry.size.width))
                                .transition(reduceMotion ? .identity : .move(edge: .bottom))
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .animation(reduceMotion ? nil : .timingCurve(0.2, 0, 0, 1, duration: 0.18), value: isPresented)
                }
            }
            .onChange(of: isPresented) {
                if isPresented { store.beginDraftSheet() } else { store.endDraftSheet() }
            }
    }
}

import SwiftUI

struct TimeSummary: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var type
    let timing: WorkoutTiming
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 4) {
                    ForEach(store.exercises) { lift in
                        Plate(cut: 3).fill(Brand.color(for: lift.muscle.group))
                            .transition(reduceMotion ? .identity : .scale(scale: 0.1, anchor: .leading).combined(with: .opacity))
                    }
                }
                .frame(height: 5)
                .animation(reduceMotion ? nil : .easeInOut(duration: 0.26), value: store.exercises)
                let layout = type.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                    : AnyLayout(HStackLayout(spacing: 5))
                layout {
                    let count = store.exercises.count
                    Text("\(count) \(count == 1 ? "lift" : "lifts") · \(timing.workSets) work sets")
                        .accessibilityIdentifier("timingCounts")
                    if !type.isAccessibilitySize { Spacer(minLength: 0) }
                    HStack(spacing: 4) {
                        Text("Est. \(timing.estimatedMinutes) min")
                        Image(systemName: "info.circle").font(.footnote)
                    }
                    .foregroundStyle(timing.estimatedMinutes > store.minutes ? Brand.caution : Brand.secondary)
                }
                .font(.footnote.weight(.medium).monospacedDigit())
                .contentTransition(reduceMotion ? .identity : .numericText())
                .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: timing)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("timeSummary")
        .accessibilityHint("Inspect work, warm-up, rest and setup time")
    }
}

struct TimingView: View {
    @Environment(WorkoutStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var type
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var visible = false
    let timing: WorkoutTiming

    var body: some View {
        NavigationStack {
            TrainingPage {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text("~\(timing.estimatedMinutes) min").font(.title.bold().monospacedDigit())
                    Text("of \(store.minutes) min").font(.subheadline).foregroundStyle(Brand.secondary)
                }
                Rule()
                row("\(timing.workSets) work sets", seconds: timing.workSeconds, color: Brand.accent)
                if timing.warmups > 0 {
                    row("\(timing.warmups) warm-up\(timing.warmups == 1 ? "" : "s")",
                        seconds: timing.warmupSeconds, color: Brand.control)
                }
                row("Between sets", seconds: timing.restSeconds, color: Brand.color(for: .pull))
                row("Setup & changes", seconds: timing.setupSeconds, color: Brand.color(for: .legs))
                Rule()
                VStack(alignment: .leading, spacing: 7) {
                    Text("About \(WorkoutTiming.secondsPerRep) seconds a rep and a minute to set up each lift.")
                    if store.exercises.contains(where: { !$0.heavy }) {
                        Text("Allow \(timing.regularRest) seconds between regular sets.")
                    }
                    if timing.warmups > 0 {
                        Text("Barbell rest is 60 seconds after a warm-up and 2½ minutes between working sets.")
                    }
                    if store.needsWeights {
                        Text("Review your weights for the final warm-up count.")
                    }
                    if timing.estimatedMinutes > store.minutes {
                        Text("This plan runs over. Swap a barbell lift or allow more time.")
                            .foregroundStyle(Brand.caution)
                    } else {
                        Text("Take more rest whenever you need it.")
                    }
                }
                .font(.footnote).foregroundStyle(Brand.secondary)
                .fixedSize(horizontal: false, vertical: true)
            }
            .navigationTitle("Time estimate")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
        .onAppear { visible = true }
        .presentationDetents(type > .large ? [.large] : [.height(528), .large])
        .presentationDragIndicator(.visible)
    }

    private func row(_ name: String, seconds: Int, color: Color) -> some View {
        VStack(spacing: 9) {
            HStack {
                Text(name)
                Spacer()
                Text(String(format: "%d:%02d", seconds / 60, seconds % 60)).monospacedDigit()
            }.font(.subheadline.weight(.medium))
            Plate(cut: 3).fill(Brand.separator).frame(height: 7)
                .overlay(alignment: .leading) {
                    Plate(cut: 3).fill(color)
                        .scaleEffect(x: visible || reduceMotion ? CGFloat(seconds) / CGFloat(max(1, timing.seconds)) : 0,
                                     y: 1, anchor: .leading)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.42).delay(0.12), value: visible)
                }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(name), \(seconds / 60) minutes and \(seconds % 60) seconds")
    }
}
